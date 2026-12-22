package com.sheetflow.excel;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;
import java.util.regex.Pattern;
import static com.sheetflow.excel.FlowEngine.*;

public final class SourceProfiler {
    private static final Pattern DATE=Pattern.compile("[0-9]{4}[-/][0-9]{1,2}[-/][0-9]{1,2}.*");
    private static final Pattern NUMBER=Pattern.compile("[-+]?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]+)?");
    public record Profile(List<SourceStats> sources,List<Join> joins){}
    public record SourceStats(int source,int rowCount,List<ColumnStats> columns){}
    public record ColumnStats(String name,String kind,int nonEmptyCount,int distinctCount,double emptyRate,
                              @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> enums){}
    private record Key(int source,List<String> fields,Map<String,Integer> counts,int rows){
        boolean unique(){return counts.size()==rows;}
        double rate(Key other){
            int matched=0;
            for(var e:counts.entrySet())if(other.counts.containsKey(e.getKey()))matched+=e.getValue();
            if(rows==0)return 0;
            return matched==rows?100:Math.min(99.99,Math.round(10000.0*matched/rows)/100.0);
        }
    }
    public record Join(int leftSource,List<String> leftKeys,int rightSource,List<String> rightKeys,
                        double leftMatchRate,double rightMatchRate,boolean leftUnique,boolean rightUnique,String suggestedJoinFn){
        double score(){return leftMatchRate+rightMatchRate+(leftUnique||rightUnique?10:0);}
    }
    private static Key key(FlowEngine engine,Sample s,int index,List<String> fields){
        var counts=new HashMap<String,Integer>();
        outer:for(var row:engine.profileRows(s.name())){
            engine.checkCancelled();
            var value=new StringBuilder();
            for(String f:fields){
                // Exact display values, as in FlowEngine.join. Never advertise a match
                // that would require changing case, whitespace or leading zeroes.
                String v=display(row.get(f));
                if(v.isEmpty())continue outer;
                value.append(v.length()).append(':').append(v);
            }
            counts.merge(value.toString(),1,Integer::sum);
        }
        return new Key(index,fields,counts,s.count());
    }
    private static void candidate(List<Join> list,Key a,Key b){
        double left=a.rate(b);
        if(left==0)return;
        list.add(new Join(a.source,a.fields,b.source,b.fields,left,b.rate(a),a.unique(),b.unique(),
                (a.unique()?"one":"many")+(b.unique()?"ToOne":"ToMany")));
    }
    private static List<Sample> readSources(FlowEngine engine,Plan plan,List<List<Upload>> inputs){
        var output=new Output("profile",plan.sources().get(0).name(),List.of());
        var samples=engine.run(new Plan(plan.sources(),List.of(),List.of(output),null,null,null),inputs).stages();
        if(samples.size()!=inputs.size())throw new IllegalArgumentException();
        return samples;
    }
    /** Stream only displayed values; never include filenames, paths or lineage. */
    public static void writeAnalysis(com.fasterxml.jackson.core.JsonGenerator out,Plan plan,List<List<Upload>> inputs,
                                     java.util.function.UnaryOperator<String> hide)throws java.io.IOException{
        var engine=new FlowEngine(()->Thread.currentThread().isInterrupted());
        int index=0;
        for(var sample:readSources(engine,plan,inputs)){
            out.writeObjectFieldStart("S"+(++index));
            out.writeArrayFieldStart("fields");
            for(String field:sample.fields())out.writeString(hide.apply(field));
            out.writeEndArray();
            out.writeArrayFieldStart("rows");
            for(var row:engine.profileRows(sample.name())){
                engine.checkCancelled();
                out.writeStartArray();
                for(String field:sample.fields())out.writeString(hide.apply(display(row.get(field))));
                out.writeEndArray();
            }
            out.writeEndArray();
            out.writeEndObject();
        }
    }

    // Measure the proposed mapping using all rows, not rounded join rates.
    // Reject a recommendation if any retained detail is unmatched or a group
    // corresponds to more than one linking value. No key values leave here.
    public record GroupCoverage(int groups,int linkedRows,long extraRows,int emptyGroups){}
    public static Optional<GroupCoverage> groupCoverage(Plan plan,List<List<Upload>> inputs,int main,
                                                        String group,String link,int other,String detail){
        var engine=new FlowEngine(()->Thread.currentThread().isInterrupted());
        var sources=readSources(engine,plan,inputs);
        var unique=new HashMap<String,String>();
        var sizes=new HashMap<String,Integer>();
        for(var row:engine.profileRows(sources.get(main-1).name())){
            engine.checkCancelled();
            String id=display(row.get(group)),key=display(row.get(link));
            if(id.isBlank())continue;
            if(key.isBlank())return Optional.empty();
            String previous=unique.putIfAbsent(id,key);
            if(previous==null)sizes.merge(key,1,Integer::sum);
            else if(!previous.equals(key))return Optional.empty();
        }
        long extra=0;
        int matched=0;
        var seen=new HashSet<String>();
        for(var row:engine.profileRows(sources.get(other-1).name())){
            engine.checkCancelled();
            String key=display(row.get(detail));
            if(key.isBlank())continue;
            var count=sizes.get(key);
            if(count==null)return Optional.empty();
            seen.add(key);
            matched++;
            extra+=count-1;
        }
        if(matched==0||matched+extra>TabularReader.MAX_ROWS)return Optional.empty();
        int missing=unique.size()-seen.stream().mapToInt(sizes::get).sum();
        return Optional.of(new GroupCoverage(unique.size(),matched,extra,missing));
    }
    // For several changing header fields, the number of distinct combinations
    // tells us whether one key determines all the others. Never return the values.
    public static int headerCombinations(Plan plan,List<List<Upload>> inputs,String input,List<String> fields){
        var engine=new FlowEngine(()->Thread.currentThread().isInterrupted());
        readSources(engine,plan,inputs);
        var combinations=new HashSet<List<String>>();
        for(var row:engine.profileRows(input)){
            engine.checkCancelled();
            combinations.add(fields.stream().map(f->display(row.get(f))).toList());
            if(combinations.size()>2000)break;
        }
        return combinations.size();
    }
    // The same stages as partition(), in source/step order. Never echo row values,
    // unrecognized field names, filenames or arbitrary text from the engine exception.
    public record SplitCheck(int stage,boolean primary,String field,boolean missing,int blankRows){}
    public static List<SplitCheck> splitChecks(FlowEngine engine,Plan plan,Preview preview,boolean layout){
        var inputs=FlowEngine.splitInputs(plan,layout);
        var checks=new ArrayList<SplitCheck>();
        int index=0;
        for(var stage:preview.stages()){
            index++;
            if(!inputs.contains(stage.name()))continue;
            String field=FlowEngine.splitField(plan.split(),stage.name());
            boolean missing=!stage.fields().contains(field);
            int blank=0;
            if(!missing)for(var row:engine.profileRows(stage.name())){
                engine.checkCancelled();
                if(display(row.get(field)).isBlank())blank++;
            }
            checks.add(new SplitCheck(index,stage.name().equals(plan.split().input()),missing?null:field,missing,blank));
        }
        return checks;
    }
    public record ColumnProfile(String name,String kind,int totalRows,int nonEmptyCount,int blankCount,
                                int distinctCount,boolean hasLeadingZeros,boolean hasWhitespacePadding,List<String> codeEnums){}
    private static boolean category(String field){
        return field.matches("(?i).*(类别|类型|状态|标志|币种|货币|方向|分类|过账代码|type|status|category|currency)")
                &&!field.matches("(?i).*(name|note|address|phone|mobile|mail|amount|price|contact|customer|account|user|id|key).*");
    }
    public static boolean safeCode(String field,String value){
        if(!value.matches("[A-Za-z0-9_/-]{1,16}")||field.matches("(?i).*(客户|姓名|名称|电话|手机|邮箱|地址|备注|金额|余额|账号|编号|合同|身份证|name|phone|email|note|amount|customer|mobile).*"))return false;
        boolean ledger=field.matches("(?i).*(科目|account( code)?)");
        return (category(field)||ledger)&&value.replaceAll("[^0-9]","").length()<(ledger?11:6);
    }
    public static List<ColumnProfile> columns(FlowEngine engine,Sample stage,List<String> fields){
        var rows=engine.profileRows(stage.name());
        var result=new ArrayList<ColumnProfile>();
        for(var field:fields){
            if(!stage.fields().contains(field))throw new IllegalArgumentException();
            boolean zeros=false,padding=false,date=true,number=true;
            var distinct=new HashSet<String>();
            int count=0;
            for(var row:rows){
                engine.checkCancelled();
                String value=display(row.get(field)),trimmed=value.strip();
                padding|=!trimmed.equals(value);
                if(trimmed.isEmpty())continue;
                count++;
                distinct.add(value);
                zeros|=trimmed.length()>1&&trimmed.charAt(0)=='0'&&Character.isDigit(trimmed.charAt(1));
                date&=DATE.matcher(trimmed).matches();
                number&=NUMBER.matcher(trimmed).matches();
            }
            // Only original categorical fields already approved by the engine's
            // low-cardinality and sensitive-header checks can supply codes.
            var codes=stage.enums().getOrDefault(field,List.of());
            if(codes.size()>12||codes.stream().anyMatch(v->!safeCode(field,v)))codes=List.of();
            result.add(new ColumnProfile(field,count==0?"empty":date?"date":number?"number":"text",
                    stage.count(),count,stage.count()-count,distinct.size(),zeros,padding,codes));
        }
        return result;
    }
    private record Keys(int rows,int blanks,Map<List<String>,Integer> counts){
        boolean unique(){return counts.size()==rows-blanks;}
        int matched(Keys other){
            return counts.entrySet().stream().filter(e->other.counts.containsKey(e.getKey())).mapToInt(Map.Entry::getValue).sum();
        }
        double rate(int matches){return rows==0?0:100.0*matches/rows;}
    }
    private static Keys keys(FlowEngine engine,Sample stage,List<String> fields){
        if(!stage.fields().containsAll(fields))throw new IllegalArgumentException();
        var counts=new HashMap<List<String>,Integer>();
        int blanks=0;
        for(var row:engine.profileRows(stage.name())){
            engine.checkCancelled();
            var key=fields.stream().map(f->display(row.get(f))).toList();
            if(key.stream().anyMatch(String::isBlank))blanks++;
            else counts.merge(key,1,Integer::sum);
        }
        return new Keys(stage.count(),blanks,counts);
    }
    private static List<String> normalized(List<String> key){
        return key.stream().map(s->s.strip().replaceFirst("^0+(?!$)","")).toList();
    }
    public record Relationship(int leftRows,int rightRows,int leftBlankKeys,int rightBlankKeys,
            int leftDistinctKeys,int rightDistinctKeys,int leftMatchedRows,double leftMatchRate,
            int rightMatchedRows,double rightMatchRate,String inferredRelation,long formatMismatchCount){}
    public static Relationship relationship(FlowEngine engine,Sample left,List<String> leftKeys,Sample right,List<String> rightKeys){
        var a=keys(engine,left,leftKeys);
        var b=keys(engine,right,rightKeys);
        int l=a.matched(b),r=b.matched(a);
        var normalizedRight=new HashSet<List<String>>();
        for(var key:b.counts.keySet())normalizedRight.add(normalized(key));
        long mismatches=a.counts.keySet().stream().filter(k->!b.counts.containsKey(k)&&normalizedRight.contains(normalized(k))).count();
        return new Relationship(a.rows,b.rows,a.blanks,b.blanks,a.counts.size(),b.counts.size(),l,a.rate(l),r,b.rate(r),
                (a.unique()?"one":"many")+(b.unique()?"ToOne":"ToMany"),mismatches);
    }
    public static Profile profile(Plan plan,List<List<Upload>> inputs){
        var engine=new FlowEngine(()->Thread.currentThread().isInterrupted());
        var samples=readSources(engine,plan,inputs);
        var sources=new ArrayList<SourceStats>();
        var keys=new ArrayList<List<Key>>();
        for(var s:samples){
            var columns=new ArrayList<ColumnStats>();
            var singles=new ArrayList<Key>();
            var rows=engine.profileRows(s.name());
            // Bound the number of in-memory key entries, especially for wide imports.
            int maxKeys=samples.size()<2?0:Math.min(24,1_000_000/samples.size()/Math.max(1,s.count()));
            for(var f:s.fields()){
                engine.checkCancelled();
                var distinct=new HashSet<String>();
                int n=0;
                boolean numeric=true,date=true;
                for(var row:rows){
                    String v=display(row.get(f));
                    if(v.isBlank())continue;
                    n++;distinct.add(v);
                    date=date&&DATE.matcher(v).matches();
                    numeric=numeric&&NUMBER.matcher(v).matches();
                }
                List<String> enums=List.of();
                if(s.enums().containsKey(f)&&s.enums().get(f).stream().allMatch(v->safeCode(f,v)))enums=s.enums().get(f);
                columns.add(new ColumnStats(f,n==0?"empty":date?"date":numeric?"number":"text",n,distinct.size(),
                        s.count()==0?0:100.0*(s.count()-n)/s.count(),enums));
                if(n>0&&singles.size()<maxKeys&&!f.matches(".*(金额|余额|单价|数量).*"))singles.add(key(engine,s,keys.size()+1,List.of(f)));
            }
            keys.add(singles);
            sources.add(new SourceStats(sources.size()+1,s.count(),columns));
        }
        var joins=new ArrayList<Join>();
        var rank=Comparator.comparingDouble(Join::score).reversed();
        for(int i=0;i<keys.size();i++)for(int j=i+1;j<keys.size();j++){
            engine.checkCancelled();
            var pair=new ArrayList<Join>();
            for(var a:keys.get(i))for(var b:keys.get(j))candidate(pair,a,b);
            var top=pair.stream().sorted(rank).limit(5).toList();
            for(int x=0;x<top.size();x++)for(int y=x+1;y<top.size();y++){
                var a=top.get(x);var b=top.get(y);
                if(a.leftKeys.equals(b.leftKeys)||a.rightKeys.equals(b.rightKeys))continue;
                candidate(pair,key(engine,samples.get(i),i+1,List.of(a.leftKeys.get(0),b.leftKeys.get(0))),
                        key(engine,samples.get(j),j+1,List.of(a.rightKeys.get(0),b.rightKeys.get(0))));
            }
            for(int width:List.of(1,2))joins.addAll(pair.stream().filter(jn->jn.leftKeys.size()==width)
                    .sorted(rank).limit(3).toList());
        }
        return new Profile(sources,joins.stream().sorted(rank).limit(20).toList());
    }
}
