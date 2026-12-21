package com.sheetflow.excel;

import com.fasterxml.jackson.databind.node.*;
import java.io.InterruptedIOException;
import java.math.BigDecimal;
import java.util.*;
import static com.sheetflow.excel.FlowEngine.display;

/** Bounded local checks of simple operators against independently aligned books.
 * No fitted constants, trial-and-error model calls or changes to the current plan. */
final class ReferenceProcesses {
    private record Expected(boolean detail,List<List<String>> values){}
    private final Map<Expected,List<String>> expected=new HashMap<>();
    private final Map<String,Set<ObjectNode>> rules=new LinkedHashMap<>();
    private final Set<String> direct=new HashSet<>();
    private long budget=1_500_000;
    private int rowCount;
    private final long deadline;
    ReferenceProcesses(Map<String,List<List<String>>> samples,Map<String,Boolean> targets,long deadline){
        this.deadline=deadline;
        for(var entry:samples.entrySet()){
            var seq=entry.getValue();
            if((seq.size()>1&&new HashSet<>(seq).size()<2)||seq.stream().flatMap(Collection::stream).allMatch(String::isBlank))continue;
            expected.computeIfAbsent(new Expected(targets.get(entry.getKey()),seq),k->new ArrayList<>()).add(entry.getKey());
        }
    }
    private boolean more()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        if(System.nanoTime()>=deadline)budget=-1;
        return (budget-=rowCount)>=0;
    }
    private boolean record(String id,String key,String column,String mode,String fn,
                           String property,String other,boolean detail,List<List<String>> seq){
        var matches=expected.get(new Expected(detail,seq));
        if(matches==null)return false;
        for(String at:matches){
            var list=rules.computeIfAbsent(at,k->new LinkedHashSet<>());
            if(list.size()>=3&&list.stream().filter(c->c.path("from").asText().equals(id)&&c.path("by").asText().equals(key))
                    .limit(3).count()==3)continue;
            var candidate=JsonNodeFactory.instance.objectNode().put("at",at).put("from",id).put("by",key)
                    .put("mode",mode).put("column",column).put("fn",fn).put("checkedFiles",seq.size());
            if(other!=null)candidate.put(property,other);
            list.add(candidate);
        }
        return true;
    }
    private static BigDecimal decimal(Map<String,Object> row,String column){
        return new BigDecimal(display(row.get(column)).replace(",",""));
    }
    private static String aggregate(List<Map<String,Object>> rows,String column,String fn){
        BigDecimal value=null;
        for(var row:rows){
            var x=decimal(row,column);
            if(value==null)value=x;
            else value=switch(fn){case "max"->value.max(x);case "min"->value.min(x);default->value.add(x);};
        }
        return value==null?"0":display(value);
    }
    private List<String> numericColumns(String key,SourceProfiler.SourceStats source,List<List<Map<String,Object>>> groups)
            throws InterruptedIOException{
        var numbers=new ArrayList<String>();
        for(var column:source.columns())if("number".equals(column.kind())&&!key.equals(column.name())){
            if(!more())break;
            String name=column.name();
            if(groups.stream().flatMap(Collection::stream).allMatch(r->{
                String value=display(r.get(name));
                return !value.isBlank()&&value.length()<=48;
            }))numbers.add(name);
        }
        return numbers;
    }
    void check(String id,String key,SourceProfiler.SourceStats source,List<List<Map<String,Object>>> groups,
               Set<String> checked)throws InterruptedIOException{
        direct.addAll(checked);
        if(expected.isEmpty()||budget<=0)return;
        rowCount=groups.stream().mapToInt(List::size).sum();
        var numbers=numericColumns(key,source,groups);
        if(rowCount>groups.size()){
            // A repeated detail key must explain the whole ordered key column before
            // attempting per-key totals. Equal min and max are ambiguous and withheld.
            for(var c:source.columns()){
                if(c.name().equals(key)||c.distinctCount()<2)continue;
                if(!more())return;
                var partitions=new ArrayList<Map<String,List<Map<String,Object>>>>();
                int count=0;
                boolean blank=false;
                for(var group:groups){
                    var buckets=new LinkedHashMap<String,List<Map<String,Object>>>();
                    for(var row:group){
                        String v=display(row.get(c.name()));
                        if(v.isBlank()){blank=true;break;}
                        buckets.computeIfAbsent(v,k->new ArrayList<>()).add(row);
                    }
                    if(blank)break;
                    count+=buckets.size();
                    partitions.add(buckets);
                }
                if(blank||count==rowCount)continue;
                var labels=partitions.stream().map(p->List.copyOf(p.keySet())).toList();
                if(!record(id,key,c.name(),"group","key","groupBy",c.name(),true,labels))continue;
                for(String column:numbers)if(!column.equals(c.name()))for(String fn:List.of("sum","min","max")){
                    if(!more())return;
                    var values=partitions.stream().map(p->p.values().stream().map(g->aggregate(g,column,fn)).toList()).toList();
                    record(id,key,column,"group",fn,"groupBy",c.name(),true,values);
                }
            }
            for(String column:numbers){
                for(String fn:List.of("min","max")){
                    if(!more())return;
                    var series=groups.stream().map(g->List.of(aggregate(g,column,fn))).toList();
                    record(id,key,column,"aggregate",fn,null,null,false,series);
                }
                for(var c:source.columns())if(c.emptyRate()>0&&c.emptyRate()<100){
                    for(String fn:List.of("empty","notEmpty")){
                        if(!more())return;
                        var filtered=groups.stream().map(g->g.stream()
                                .filter(r->display(r.get(c.name())).isBlank()==fn.equals("empty")).toList()).toList();
                        if(filtered.stream().mapToInt(List::size).sum()==rowCount)continue;
                        var series=filtered.stream().map(g->List.of(aggregate(g,column,"sum"))).toList();
                        record(id,key,column,"filteredSum",fn,"where",c.name(),false,series);
                    }
                }
            }
        }
        calculations(id,key,groups,numbers,null,"","");
    }
    // Evaluate only the band supporting this ordering. Keep tentative results
    // separate until the sort has independent corroboration.
    Map<String,Set<ObjectNode>> sortedCalculations(String id,String key,SourceProfiler.SourceStats source,
            List<List<Map<String,Object>>> groups,Set<String> band,String sortBy,String order)throws InterruptedIOException{
        rowCount=groups.stream().mapToInt(List::size).sum();
        var numbers=numericColumns(key,source,groups);
        return calculations(id,key,groups,numbers,band,sortBy,order);
    }
    void accept(Map<String,Set<ObjectNode>> sorted,Set<String> mapped){
        direct.addAll(mapped);
        sorted.forEach((at,items)->rules.computeIfAbsent(at,k->new LinkedHashSet<>()).addAll(items));
    }
    private Map<String,Set<ObjectNode>> calculations(String id,String key,List<List<Map<String,Object>>> groups,
            List<String> numbers,Set<String> band,String sortBy,String order)throws InterruptedIOException{
        var sorted=new LinkedHashMap<String,Set<ObjectNode>>();
        if(expected.isEmpty())return sorted;
        for(String column:numbers)for(String arg:numbers)if(!column.equals(arg)){
            for(String fn:List.of("sub","add","mul")){
                if(!fn.equals("sub")&&column.compareTo(arg)>0)continue;
                if(!more())return sorted;
                var series=groups.stream().map(g->g.stream().map(r->{
                    var a=decimal(r,column);
                    var b=decimal(r,arg);
                    return display(switch(fn){case "add"->a.add(b);case "sub"->a.subtract(b);default->a.multiply(b);});
                }).toList()).toList();
                if(band==null)record(id,key,column,"calc",fn,"arg",arg,true,series);
                else for(String at:expected.getOrDefault(new Expected(true,series),List.of()))if(band.contains(at)){
                    var list=sorted.computeIfAbsent(at,k->new LinkedHashSet<>());
                    if(list.size()<3)list.add(JsonNodeFactory.instance.objectNode().put("at",at).put("from",id)
                            .put("by",key).put("column",column).put("mode","calc").put("arg",arg).put("fn",fn)
                            .put("sortBy",sortBy).put("order",order).put("checkedFiles",groups.size()));
                }
            }
        }
        return sorted;
    }
    void write(ObjectNode result){
        var out=result.putArray("processCandidates");
        var conflicts=result.putArray("ambiguousCandidates");
        if(budget<0){result.put("partial",true);return;}
        int ambiguous=0;
        var names=result.path("filenameCandidate");
        for(var entry:rules.entrySet())if(!direct.contains(entry.getKey())){
            // Several functionally equivalent columns may partition a source the same way.
            // Only an independently supported naming pattern can distinguish such keys.
            var candidates=entry.getValue().stream().filter(rule->!names.path("from").equals(rule.path("from"))
                    ||names.path("by").equals(rule.path("by"))).toList();
            if(candidates.isEmpty())continue;
            if(candidates.size()!=1){
                ambiguous++;
                if(conflicts.size()<4){
                    var options=conflicts.addObject().put("at",entry.getKey()).putArray("options");
                    candidates.stream().limit(3).forEach(options::add);
                }else result.put("partial",true);
                continue;
            }
            if(out.size()>=16){result.put("partial",true);continue;}
            out.add(candidates.get(0));
        }
        if(ambiguous>0)result.put("ambiguousProcesses",ambiguous);
    }
}
