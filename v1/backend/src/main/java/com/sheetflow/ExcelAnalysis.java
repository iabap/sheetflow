package com.sheetflow;

import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.SourceProfiler.*;
import java.util.*;
import java.util.regex.Pattern;

/** Bounded, read-only evidence for the planner. Only source ordinals, header
 * names and counts leave the profiler. No sample rows, enums or origin metadata. */
final class ExcelAnalysis {
    private ExcelAnalysis(){}
    private static final Pattern ID=Pattern.compile("(?i)(编号|编码|代码|序号|单号|批号|工号|标识|主键|号|名称|分组|部门|组别|类别|id|code|number|key|name|group|no\\.?)$");
    private static final JsonNodeFactory N=JsonNodeFactory.instance;
    private static String id(int source){return "S"+source;}
    private static boolean identifier(ColumnStats c){return ID.matcher(c.name().strip()).find();}

    static ObjectNode describe(Profile profile,TemplateDesign.Survey survey){
        var out=N.objectNode();
        var groups=out.putArray("grouping");
        var relations=out.putArray("relationships");
        var notes=out.putArray("notes");
        var headers=new HashSet<String>();
        var owners=new HashMap<String,Set<Integer>>();
        var bySource=new HashMap<Integer,Map<String,ColumnStats>>();
        for(var source:profile.sources()){
            var columns=new HashMap<String,ColumnStats>();
            bySource.put(source.source(),columns);
            for(var c:source.columns()){
                columns.put(c.name(),c);
                owners.computeIfAbsent(TemplateDesign.key(c.name()),k->new TreeSet<>()).add(source.source());
            }
        }
        if(survey!=null){
            var layout=out.putArray("layout");
            for(var region:survey.regions()){
                if(layout.size()>=10){out.put("layoutPartial",true);break;}
                var matches=new TreeSet<Integer>();
                int unknown=0,ambiguous=0;
                for(var title:region.targets().values()){
                    String key=TemplateDesign.key(title);
                    if("first".equals(region.mode()))headers.add(key);
                    var candidates=owners.getOrDefault(key,Set.of());
                    if(candidates.isEmpty())unknown++;
                    else if(candidates.size()>1)ambiguous++;
                    matches.addAll(candidates);
                }
                var area=layout.addObject().put("page",region.page()).put("row",region.row())
                        .put("mode",region.mode()).put("targets",region.targets().size())
                        .put("unmatched",unknown).put("ambiguous",ambiguous);
                var sources=area.putArray("matchingSources");
                matches.forEach(s->sources.add(id(s)));
            }
            if(survey.unresolved()||!survey.unmatched().isEmpty())out.put("layoutPartial",true);
        }
        var shared=new HashMap<Integer,Set<String>>();
        boolean multiple=false;
        for(var j:profile.joins()){
            if(relations.size()>=4)break;
            if(j.leftKeys().size()!=1||j.rightKeys().size()!=1)continue;
            var a=bySource.get(j.leftSource()).get(j.leftKeys().get(0));
            var b=bySource.get(j.rightSource()).get(j.rightKeys().get(0));
            if(a==null||b==null)continue;
            shared.computeIfAbsent(j.leftSource(),k->new HashSet<>()).add(a.name());
            shared.computeIfAbsent(j.rightSource(),k->new HashSet<>()).add(b.name());
            // Profiler uniqueness includes blank rows. Blank keys must not be
            // mistaken for evidence of duplicate values among actual keys.
            boolean leftMany=a.distinctCount()<a.nonEmptyCount(),rightMany=b.distinctCount()<b.nonEmptyCount();
            var relation=relations.addObject().put("left",id(j.leftSource())+"."+a.name())
                    .put("right",id(j.rightSource())+"."+b.name())
                    .put("leftMatchPct",j.leftMatchRate()).put("rightMatchPct",j.rightMatchRate())
                    .put("nonBlankCardinality",(leftMany?"many":"one")+(rightMany?"ToMany":"ToOne"));
            if(leftMany&&rightMany){
                relation.put("risk","possibleFanout");
                multiple=true;
            }
        }
        if(multiple)notes.add("两侧都存在重复键，横向关联可能放大行数。各页独立展示时可按对应键分文件，保留各表明细。");
        for(var source:profile.sources()){
            if(groups.size()>=12)break;
            var linked=shared.getOrDefault(source.source(),Set.of());
            var candidates=source.columns().stream().filter(c->c.nonEmptyCount()>0)
                    .filter(c->identifier(c)||linked.contains(c.name())||headers.contains(TemplateDesign.key(c.name())))
                    .sorted(Comparator.comparingInt((ColumnStats c)->linked.contains(c.name())?0:identifier(c)?1:2))
                    .limit(Math.min(5,12-groups.size())).toList();
            var seen=new LinkedHashMap<Integer,String>();
            for(var c:candidates){
                var g=groups.addObject().put("source",id(source.source())).put("column",c.name())
                        .put("groups",c.distinctCount()).put("blankRows",source.rowCount()-c.nonEmptyCount())
                        .put("uniqueNonBlank",c.distinctCount()==c.nonEmptyCount());
                if(linked.contains(c.name()))g.put("crossTable",true);
                if(identifier(c))seen.putIfAbsent(c.distinctCount(),c.name());
            }
            if(seen.size()>1&&notes.size()<4){
                var labels=new StringJoiner("、");
                seen.forEach((n,name)->labels.add("「"+name+"」"+n+" 组"));
                notes.add(id(source.source())+" 不同分组列的非空组数不同，"+labels+"。按用户要求确定每份文件代表什么。");
            }
        }
        return out;
    }

    // Trace sums back through row-preserving operations only. A filter, group
    // or deduplication might remove the repetition and must stop this trace.
    private static Map<String,Set<String>> summedFields(Plan plan){
        var sums=new HashMap<String,Set<String>>();
        if(plan.bindings()!=null)for(var mark:plan.bindings())if("sum".equals(mark.mode()))
            sums.computeIfAbsent(mark.input(),k->new HashSet<>()).add(mark.field());
        for(var s:plan.steps())if("group".equals(s.op())&&s.metrics()!=null)
            for(var metric:s.metrics())if("sum".equals(metric.fn()))
                sums.computeIfAbsent(s.input(),k->new HashSet<>()).add(metric.field());
        for(int i=plan.steps().size()-1;i>=0;i--){
            var step=plan.steps().get(i);
            var fields=sums.get(step.name());
            if(fields==null||fields.isEmpty())continue;
            var prior=sums.computeIfAbsent(step.input(),k->new HashSet<>());
            switch(step.op()){
                case "sort" -> prior.addAll(fields);
                case "calc","if","formula" -> {
                    for(String f:fields)if(!f.equals(step.as()))prior.add(f);
                }
                case "select" -> {
                    if(step.metrics()==null||step.metrics().isEmpty())prior.addAll(fields);
                    else for(var c:step.metrics()){
                        var alias=c.as()==null||c.as().isBlank()?c.field():c.as();
                        if(fields.contains(alias))prior.add(c.field());
                    }
                }
            }
        }
        return sums;
    }
    static List<String> review(Plan plan,Preview preview){return review(plan,preview,null);}
    static List<String> review(Plan plan,Preview preview,FlowEngine engine){
        if(preview.error()!=null)return List.of();
        var notes=new ArrayList<String>();
        var stages=new HashMap<String,Sample>();
        for(var s:preview.stages())stages.put(s.name(),s);
        var sums=summedFields(plan);
        int step=0;
        for(var s:plan.steps()){
            if(notes.size()>=6)break;
            String at="第 "+(++step)+" 步";
            if(!stages.containsKey(s.input())||!stages.containsKey(s.name()))continue;
            int before=stages.get(s.input()).count(),after=stages.get(s.name()).count();
            switch(s.op()){
                case "join" -> {
                    var audit=engine==null?null:JoinAudit.inspect(engine,s);
                    if(after>before){
                        String detail=audit!=null&&audit.manyToManyGroups()>0?
                                "有 "+audit.manyToManyGroups()+" 组发生多对多匹配，":"";
                        notes.add(at+"关联后从 "+before+" 行增加到 "+after+" 行，"+detail+"请核对左表金额是否重复计入。");
                    }
                    if(audit!=null&&audit.reusedRight()>0){
                        // Reusing a lookup text does not imply double counting.
                        var rightFields=stages.get(s.right()).fields();
                        var leftFields=stages.get(s.input()).fields();
                        var targets=sums.getOrDefault(s.name(),Set.of());
                        if(rightFields.stream().filter(f->!s.match().contains(f)).anyMatch(f->targets.contains(leftFields.contains(f)?s.right()+"."+f:f)))
                            notes.add(at+"有 "+audit.reusedRight()+" 条右表记录被多次匹配，直接求和会重复计入右表数值。");
                    }
                    if(audit!=null&&audit.unmatchedLeft()>0)
                        notes.add(at+"有 "+audit.unmatchedLeft()+" 行未匹配到右表，补入的字段为空。");
                }
                case "subtotal","ledger" -> {
                    var fields="subtotal".equals(s.op())?s.match():List.of("借方","贷方","滚动余额");
                    if(after>before&&!Collections.disjoint(fields,sums.getOrDefault(s.name(),Set.of())))
                        notes.add(at+"已插入 "+(after-before)+" 行小计，直接求和会同时计入明细和小计，请核对合计范围。");
                }
                case "filter" -> {
                    if(before>0&&after==0)notes.add(at+"筛选后从 "+before+" 行变为 0 行，请核对条件。");
                }
                case "sort","calc","if","select","formula" -> {
                    if(before!=after)notes.add(at+"逐行处理前后行数不一致，请检查明细范围。");
                }
            }
        }
        return List.copyOf(notes);
    }
}
