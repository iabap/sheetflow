package com.sheetflow.excel;

import com.fasterxml.jackson.databind.node.*;
import java.io.InterruptedIOException;
import java.math.BigDecimal;
import java.util.*;
import static com.sheetflow.excel.FlowEngine.display;

/** A band is always compared in file order, including blanks and duplicates.
 * Permutations, source rows, and unmatched values never leave this class. */
final class ReferenceDetails {
    private record Order(String field,String fn,List<List<Map<String,Object>>> groups){}
    private record Hit(Order order,Map<String,List<String>> mapped,Set<String> verified){
        Hit(Order order,Map<String,List<String>> mapped){this(order,mapped,mapped.keySet());}
    }
    private final ObjectNode result;
    private final ArrayNode sorts,filters,ledgers,mappings;
    private final ReferenceProcesses processes;
    private final long deadline;
    private long budget=2_000_000;
    private final Map<String,Map<List<List<String>>,List<String>>> bands=new LinkedHashMap<>();

    ReferenceDetails(ObjectNode result,ReferenceProcesses processes,long deadline,
                     Map<String,List<List<String>>> samples,Map<String,Boolean> targets){
        this.result=result;
        this.processes=processes;
        this.deadline=deadline;
        sorts=result.putArray("sortCandidates");
        filters=result.putArray("filterCandidates");
        ledgers=result.putArray("ledgerCandidates");
        mappings=result.withArray("mappingCandidates");
        samples.forEach((at,seq)->{
            if(targets.get(at)&&seq.stream().flatMap(Collection::stream).anyMatch(v->!v.isBlank()))
                bands.computeIfAbsent(at.substring(0,at.indexOf('!')),k->new LinkedHashMap<>())
                        .computeIfAbsent(seq,k->new ArrayList<>()).add(at);
        });
    }
    private boolean more(long cost)throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        if((budget-=cost)>=0&&System.nanoTime()<deadline)return true;
        result.put("partial",true);
        budget=-1;
        return false;
    }
    private static ObjectNode base(String id,String key,int count){
        return JsonNodeFactory.instance.objectNode().put("from",id).put("by",key).put("checkedFiles",count);
    }
    void check(String id,String key,SourceProfiler.SourceStats source,List<List<Map<String,Object>>> groups)
            throws InterruptedIOException{
        int rows=groups.stream().mapToInt(List::size).sum();
        if(rows<2)return;
        for(var band:bands.values()){
            var shape=band.keySet().iterator().next();
            int retained=0;
            boolean subset=true,subtotal=true;
            for(int i=0;i<groups.size();i++){
                int n=shape.get(i).size(),size=groups.get(i).size();
                retained+=n;
                subset&=n<=size;
                subtotal&=n==size+1;
            }
            if(!more(rows))return;
            var scan=new Scan(id,key,source,band,rows,retained);
            if(subset&&retained<rows)scan.filter(groups);
            else if(rows>groups.size()&&(subtotal||subset))scan.full(groups,subtotal);
        }
    }
    private final class Scan {
        final String id,key;
        final SourceProfiler.SourceStats source;
        final Map<List<List<String>>,List<String>> band;
        final Set<String> positions=new LinkedHashSet<>();
        final int rows,retained;
        Scan(String id,String key,SourceProfiler.SourceStats source,Map<List<List<String>>,List<String>> band,int rows,int retained){
            this.id=id;this.key=key;this.source=source;this.band=band;this.rows=rows;this.retained=retained;
            band.values().forEach(positions::addAll);
        }
        private Map<String,List<String>> match(Order order)throws InterruptedIOException{
            var mapped=new LinkedHashMap<String,List<String>>();
            for(var c:source.columns()){
                if(c.distinctCount()<2)continue;
                if(!more(retained))break;
                var seq=order.groups.stream().map(g->g.stream().map(r->display(r.get(c.name()))).toList()).toList();
                var ats=band.get(seq);
                if(ats==null||seq.stream().flatMap(Collection::stream).filter(v->!v.isBlank()).distinct().limit(2).count()<2)continue;
                for(String at:ats)mapped.computeIfAbsent(at,k->new ArrayList<>()).add(c.name());
            }
            return mapped;
        }
        private void mappings(Hit hit,ObjectNode filter){
            hit.mapped.forEach((at,columns)->{
                for(String column:columns){
                    if(mappings.size()>=24){result.put("partial",true);return;}
                    var rule=base(id,key,hit.order.groups.size()).put("at",at).put("mode","rows").put("column",column);
                    if(!hit.order.field.isEmpty())rule.put("sortBy",hit.order.field).put("order",hit.order.fn);
                    if(filter!=null)rule.put("filtered",true).set("filter",filter);
                    mappings.add(rule);
                }
            });
        }
        // Stable sort with empty cells last, using the same date parser as FlowEngine.
        private Order sorted(List<List<Map<String,Object>>> groups,SourceProfiler.ColumnStats c,boolean desc){
            String field=c.name();
            boolean numeric="number".equals(c.kind());
            var values=new IdentityHashMap<Map<String,Object>,String>();
            var numbers=new IdentityHashMap<Map<String,Object>,BigDecimal>();
            var dates=new IdentityHashMap<Map<String,Object>,java.time.LocalDate>();
            for(var group:groups)for(var row:group){
                String value=display(row.get(field));
                if(value.isEmpty())continue;
                values.put(row,value);
                if(numeric){
                    if(value.length()>48)return null;
                    numbers.put(row,new BigDecimal(value.replace(",","")));
                }else{
                    var date=FlowEngine.parseDate(value);
                    if(date!=null)dates.put(row,date);
                }
            }
            Comparator<Map<String,Object>> cmp=numeric?Comparator.comparing(numbers::get)
                    :dates.size()==values.size()?Comparator.comparing(dates::get):Comparator.comparing(values::get);
            Comparator<Map<String,Object>> compare=(a,b)->{
                if(!values.containsKey(a)||!values.containsKey(b))
                    return Boolean.compare(values.containsKey(b),values.containsKey(a));
                return desc?cmp.compare(b,a):cmp.compare(a,b);
            };
            var sorted=groups.stream().map(g->g.stream().sorted(compare).toList()).toList();
            if(sorted.equals(groups))return null;
            return new Order(field,numeric?(desc?"numDesc":"numAsc"):(desc?"desc":"asc"),sorted);
        }
        private List<Hit> orders(List<List<Map<String,Object>>> groups,boolean subtotal,boolean ledger,
                                 Set<String> raw)throws InterruptedIOException{
            var best=new ArrayList<Hit>();
            int score=raw.size();
            for(var c:source.columns()){
                if(c.distinctCount()<2||c.name().equals(key))continue;
                for(boolean desc:new boolean[]{false,true}){
                    if(!more(8L*retained))return List.of();
                    var order=sorted(groups,c,desc);
                    if(order==null)continue;
                    var verified=ledger?ledger(order,subtotal):new HashSet<String>();
                    if(subtotal)continue;
                    var mapped=match(order);
                    verified.addAll(mapped.keySet());
                    if(verified.size()<score||raw.containsAll(verified))continue;
                    if(verified.size()>score){best.clear();score=verified.size();}
                    if(best.size()<3)best.add(new Hit(order,mapped,verified));
                }
            }
            return budget<0?List.of():best;
        }
        void full(List<List<Map<String,Object>>> groups,boolean subtotal)throws InterruptedIOException{
            var raw=new Order("","",groups);
            var direct=positions.size()>=2?ledger(raw,subtotal):new HashSet<String>();
            boolean tryLedger=positions.size()>=2&&direct.isEmpty();
            if(subtotal&&!tryLedger)return;
            if(!subtotal)direct.addAll(match(raw).keySet());
            if(direct.size()==positions.size())return;
            var best=orders(groups,subtotal,tryLedger,direct);
            if(best.size()>2)result.put("partial",true);
            for(var hit:best){
                var order=hit.order;
                var verified=new LinkedHashSet<>(hit.verified);
                Map<String,Set<ObjectNode>> calc=Map.of();
                if(best.size()==1&&verified.size()<positions.size()){
                    calc=processes.sortedCalculations(id,key,source,order.groups,positions,order.field,order.fn);
                    verified.addAll(calc.keySet());
                }
                if(verified.size()<2&&verified.size()!=positions.size())continue;
                if(sorts.size()>=2){result.put("partial",true);return;}
                sorts.add(base(id,key,groups.size()).put("sortBy",order.field).put("order",order.fn)
                        .put("verifiedCells",verified.size()));
                mappings(hit,null);
                if(best.size()==1)processes.accept(calc,hit.mapped.keySet());
            }
        }
        void filter(List<List<Map<String,Object>>> groups)throws InterruptedIOException{
            for(var c:source.columns()){
                if(filters.size()>=6||!more(rows))return;
                if(c.emptyRate()>0&&c.emptyRate()<100){
                    test(groups,c.name(),"notEmpty",List.of());
                    test(groups,c.name(),"empty",List.of());
                }
                if(c.distinctCount()<2||c.distinctCount()>12||c.emptyRate()>0||"date".equals(c.kind()))continue;
                var values=new LinkedHashMap<String,Integer>();
                boolean safe=true;
                outer:for(var g:groups)for(var row:g){
                    String v=display(row.get(c.name()));
                    if(values.merge(v,1,Integer::sum)==1&&(!SourceProfiler.safeCode(c.name(),v)||FlowEngine.parseDate(v)!=null)){
                        safe=false;
                        break outer;
                    }
                }
                // Rows with a blank split key may have been excluded. Never
                // infer an enum until the complete source vocabulary is checked.
                if(!safe||values.size()!=c.distinctCount())continue;
                var codes=List.copyOf(values.keySet());
                for(int width=1;width<=Math.min(3,codes.size()-1);width++)
                    combinations(groups,c.name(),codes,values,0,width,new ArrayList<>());
            }
        }
        private void combinations(List<List<Map<String,Object>>> groups,String column,List<String> codes,
                                  Map<String,Integer> counts,int start,int left,List<String> chosen)throws InterruptedIOException{
            if(filters.size()>=6||budget<0)return;
            if(left==0){
                int total=chosen.stream().mapToInt(counts::get).sum();
                if(total==rows-retained)test(groups,column,chosen.size()==1?"ne":"notIn",chosen);
                if(total==retained)test(groups,column,chosen.size()==1?"eq":"in",chosen);
                return;
            }
            for(int i=start;i<=codes.size()-left;i++){
                chosen.add(codes.get(i));
                combinations(groups,column,codes,counts,i+1,left-1,chosen);
                chosen.remove(chosen.size()-1);
            }
        }
        private void test(List<List<Map<String,Object>>> groups,String column,String fn,List<String> codes)
                throws InterruptedIOException{
            if(filters.size()>=6||!more(rows))return;
            var shape=band.keySet().iterator().next();
            var subset=new ArrayList<List<Map<String,Object>>>();
            boolean include=Set.of("empty","eq","in").contains(fn);
            for(var g:groups){
                var kept=g.stream().filter(r->{
                    String value=display(r.get(column));
                    return (codes.isEmpty()?value.isEmpty():codes.contains(value))==include;
                }).toList();
                if(kept.size()!=shape.get(subset.size()).size())return;
                subset.add(kept);
            }
            var raw=new Order("","",subset);
            var hit=new Hit(raw,match(raw));
            if(hit.mapped.isEmpty()){
                var sorted=orders(subset,false,false,Set.of());
                if(sorted.size()!=1)return;
                hit=sorted.get(0);
            }
            if(budget<0)return;
            var filter=base(id,key,groups.size()).put("column",column).put("fn",fn).put("value",String.join(",",codes))
                    .put("excludedRows",rows-retained).put("retainedRows",retained).put("verifiedCells",hit.mapped.size());
            if(!hit.order.field.isEmpty())filter.put("sortBy",hit.order.field).put("order",hit.order.fn);
            boolean duplicate=false;
            for(var existing:filters)if(existing.equals(filter))duplicate=true;
            if(!duplicate)filters.add(filter);
            mappings(hit,filter);
        }
        private Set<String> ledger(Order order,boolean subtotal)throws InterruptedIOException{
            var verified=new HashSet<String>();
            for(var c:source.columns()){
                if(ledgers.size()>=4)break;
                if(!"number".equals(c.kind())||c.name().equals(key)||c.emptyRate()>0)continue;
                if(!more(3L*rows))break;
                var debit=new ArrayList<List<String>>();
                var credit=new ArrayList<List<String>>();
                var balance=new ArrayList<List<String>>();
                boolean positive=false,negative=false,valid=true;
                for(var group:order.groups){
                    var d=new ArrayList<String>();var cr=new ArrayList<String>();var b=new ArrayList<String>();
                    BigDecimal plus=BigDecimal.ZERO,minus=BigDecimal.ZERO;
                    for(var row:group){
                        String value=display(row.get(c.name()));
                        if(value.length()>48){valid=false;break;}
                        var x=new BigDecimal(value.replace(",",""));
                        if(x.signum()>=0){plus=plus.add(x);positive|=x.signum()>0;d.add(display(x));cr.add("");}
                        else{minus=minus.subtract(x);negative=true;d.add("");cr.add(display(x.negate()));}
                        b.add(display(plus.subtract(minus)));
                    }
                    if(subtotal){d.add(display(plus));cr.add(display(minus));b.add(display(plus.subtract(minus)));}
                    debit.add(d);credit.add(cr);balance.add(b);
                }
                if(!valid||!positive&&!negative)continue;
                String d=unique(debit),cr=unique(credit),b=unique(balance);
                var matched=new HashSet<>(Arrays.asList(d,cr,b));
                matched.remove(null);
                if(matched.size()<2)continue;
                verified.addAll(matched);
                ledgers.add(base(id,key,order.groups.size()).put("amount",c.name()).put("sortBy",order.field)
                        .put("order",order.fn).put("debitAt",d).put("creditAt",cr).put("balanceAt",b).put("hasSubtotal",subtotal));
            }
            return verified;
        }
        private String unique(List<List<String>> values){
            var matches=band.get(values);
            return matches!=null&&matches.size()==1?matches.get(0):null;
        }
    }
}
