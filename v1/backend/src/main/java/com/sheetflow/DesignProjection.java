package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.DesignProtocol.Invalid;
import java.util.*;

/** A model-selected independent table has one output row per input row.
 * Convert its predicates to the existing filter/formula vocabulary locally.
 * No source, predicate, grouping column or business value is selected here. */
record DesignProjection(ObjectNode program,Map<String,String> results,ObjectNode split,ObjectNode bound,List<String> notes) {
    private static final JsonNodeFactory N=JsonNodeFactory.instance;
    // Only describe matching columns. Never send key values. The final trial
    // still checks every row, since percentages in the profile are rounded.
    static ObjectNode choices(JsonNode evidence){
        var options=N.objectNode();
        for(var pair:evidence.path("possibleJoins")){
            if(pair.path("leftKeys").size()!=1||pair.path("rightKeys").size()!=1)continue;
            for(String main:List.of("left","right")){
                String other=main.equals("left")?"right":"left";
                int a=pair.path(main+"Source").asInt(),b=pair.path(other+"Source").asInt();
                String x=pair.at("/"+main+"Keys/0").asText(),y=pair.at("/"+other+"Keys/0").asText();
                var facts=evidence.path("sourceFacts");
                int blankA=blanks(facts,a,x),blankB=blanks(facts,b,y);
                int total=facts.path(b-1).path("rowCount").asInt();
                if(blankA<0||blankB<0||total<=blankB)continue;
                double rate=pair.path(other+"MatchRate").asDouble();
                if(rate+0.011<100.0*(total-blankB)/total)continue;
                var option=options.putObject("K"+(options.size()+1)).put("primary","S"+a);
                option.putObject("by").put("S"+a,x).put("S"+b,y);
                option.putObject("excludeBlankRows").put("S"+a,blankA).put("S"+b,blankB);
            }
        }
        return options;
    }
    private static int blanks(JsonNode facts,int id,String name){
        var source=facts.path(id-1);
        for(var col:source.path("columns"))if(name.equals(col.path(0).asText()))
            return source.path("rowCount").asInt()-col.path(2).asInt();
        return -1;
    }
    static boolean hasEmptyKey(JsonNode spec,JsonNode facts){
        for(var t:spec.path("tables")){
            String id=t.path("from").asText();
            if(!t.path("skipBlank").asBoolean()&&blanks(facts,Integer.parseInt(id.substring(1)),t.path("by").asText())>0)
                return true;
        }
        return false;
    }
    static void applyChoice(ObjectNode spec,JsonNode option)throws Invalid{
        if(option==null)return;
        var by=option.path("by");
        if(spec.path("tables").size()!=by.size())throw new Invalid("$.group","选定的分组方案与取值表数量不一致");
        spec.put("primary",option.path("primary").asText());
        for(var n:spec.path("tables")){
            var id=n.path("from").asText();
            if(!by.has(id))throw new Invalid("$.group","选定的分组方案未覆盖全部取值表");
            ((ObjectNode)n).put("by",by.get(id).asText()).put("skipBlank",option.path("excludeBlankRows").path(id).asInt()>0);
        }
    }
    // For explicitly shared details, retain the original primary rows and
    // build a separate relation with exactly one row per (group, key).
    // Joining directly to the primary rows would multiply the detail twice.
    static void applySharedKeys(ObjectNode spec,JsonNode selected)throws Invalid{
        String primary=selected.get("source").asText();
        var repeat=selected.get("repeat");
        spec.put("primary",primary);
        if(spec.path("tables").size()!=2)throw new Invalid("$.tables","分组和明细需要分别提供两张表的取值条件");
        for(var item:spec.get("tables")){
            var table=(ObjectNode)item;
            table.put("skipBlank",true).set("by",primary.equals(table.get("from").asText())?selected.get("column"):repeat.get("field"));
        }
    }
    void shareDetails(JsonNode selected,JsonNode sources)throws Invalid{
        var repeat=selected.get("repeat");
        String main=selected.get("source").asText(),by=selected.get("column").asText();
        String other=repeat.get("other").asText(),field=repeat.get("field").asText(),link=repeat.get("link").asText();
        if(!results.containsKey(main)||!results.containsKey(other))throw new Invalid("$.tables","分组和明细必须来自两张不同的表");
        var steps=program.withArray("steps");
        var used=new HashSet<String>();
        for(var col:sources.path(other).path("columns"))used.add(col.asText());
        for(var step:steps)if(step.has("as"))used.add(step.get("as").asText());
        used.add(link);
        String alias="对应分组";
        for(int i=2;used.contains(alias);i++)alias="对应分组"+i;
        var select=steps.addObject().put("op","select").put("name","分组对应列").put("from",results.get(main)).putArray("columns");
        select.addObject().put("column",link);
        select.addObject().put("column",by).put("as",alias);
        steps.addObject().put("op","filter").put("name","有效对应关系").put("from","分组对应列")
                .put("column",link).put("test","notEmpty");
        steps.addObject().put("op","dedup").put("name","唯一对应关系").put("from","有效对应关系")
                .put("keep","first").putArray("by").add(link).add(alias);
        String mapped=other+" · 按对应组列明细";
        steps.addObject().put("op","join").put("name",mapped).put("from",results.get(other))
                .put("right","唯一对应关系").put("relation","manyToMany").putArray("on")
                .addObject().put("left",field).put("right",link);
        results.put(other,mapped);
        split.putArray("keys").addObject().put("from",mapped).put("by",alias);
        notes.remove(other+" 按「"+field+"」分组。");
        notes.add(0,"按已选规则，同一「"+link+"」的明细在每个对应的「"+by+"」中各列一次。跨文件相加会重复计入，请核对。");
    }
    // The template inspector describes a vertical total as 合计 / <heading>.
    // A single conditional field supplies both positions, only when there
    // is exactly one matching detail on that page and in that column.
    void pairConditionCells(JsonNode targets){
        var slots=new LinkedHashMap<String,List<String>>();
        targets.fields().forEachRemaining(entry->{
            String label=entry.getValue().asText(),at=entry.getKey();
            boolean detail=label.startsWith("明细 "),total=label.startsWith("单值 合计 / ");
            if(!detail&&!total)return;
            String name=label.substring((detail?"明细 ":"单值 合计 / ").length()).strip();
            if(!name.isEmpty())slots.computeIfAbsent(at.replaceFirst("[0-9]+$","")+" "+name,k->new ArrayList<>()).add(at);
        });
        for(var pair:slots.values()){
            if(pair.size()!=2)continue;
            String a=pair.get(0),b=pair.get(1);
            if(bound.has(a)==bound.has(b))continue;
            String used=bound.has(a)?a:b,other=bound.has(a)?b:a;
            boolean detail=targets.path(other).asText().startsWith("明细 ");
            if(targets.path(used).asText().startsWith("明细 ")==detail)continue;
            ObjectNode rule=bound.get(used).deepCopy();
            bound.set(other,rule.put("mode",detail?"rows":"sum"));
            notes.add(used+" 与 "+other+" 按同列同名的明细及合计共用「"+rule.get("column").asText()+"」，请核对。");
        }
    }
    // Never let a guessed mapping duplicate a typed condition or copy a
    // directly named field into a different, unsupported detail column.
    private void checkRowCopies(ObjectNode map,JsonNode targets){
        var rows=new LinkedHashMap<List<String>,List<String>>();
        map.fields().forEachRemaining(e->{
            JsonNode cell=e.getValue();
            if(!"rows".equals(cell.path("mode").asText())||!cell.has("column"))return;
            String at=e.getKey(),row=at.replaceFirst("![A-Z]+","!");
            var key=List.of(row,cell.path("from").asText(),cell.path("column").asText());
            rows.computeIfAbsent(key,k->new ArrayList<>()).add(at);
        });
        for(var entry:rows.entrySet()){
            var cells=entry.getValue();
            if(cells.size()<2)continue;
            var column=TemplateDesign.key(entry.getKey().get(2));
            var reliable=cells.stream().filter(at->bound.has(at)||
                    TemplateDesign.key(targets.path(at).asText().replaceFirst("^明细 ","")).equals(column)).toList();
            if(reliable.size()!=1)continue;
            String matched=reliable.get(0);
            for(String other:cells)if(!targets.path(other).equals(targets.path(matched))){
                map.remove(other);
                notes.add(other+" 与 "+matched+" 重复取值且缺少对应依据，暂不填入，请核对。");
            }
        }
    }
    void expand(ObjectNode response,JsonNode targets,DesignCompiler.Work work)throws Invalid{
        var map=(ObjectNode)response.get("fills");
        map.setAll(bound);
        checkRowCopies(map,targets);
        var fills=response.putArray("fills");
        for(var it=map.fields();it.hasNext();){
            var cell=it.next();
            var rule=cell.getValue();
            if(rule.path("mode").asText().equals("keep"))continue;
            String table=results.get(rule.path("from").asText());
            if(table==null||!rule.has("column"))throw new Invalid("$.fills",cell.getKey()+" 缺少取值表或字段");
            // A model may copy an unmatched destination heading into "column".
            // A missing source does not justify substituting a different field.
            String column=rule.get("column").asText();
            String title=targets.path(cell.getKey()).asText().replaceFirst("^(明细|单值) ","");
            if(!bound.has(cell.getKey())&&TemplateDesign.key(column).equals(TemplateDesign.key(title))){
                try{work.tables().get(table).model().resolve(column,"$.fills");}
                catch(DesignFields.Missing e){
                    notes.add(cell.getKey()+" 的「"+column+"」在取值表中不存在，暂不填入，请核对。");
                    continue;
                }
            }
            fills.addObject().put("at",cell.getKey()).put("from",table)
                    .put("column",column).put("mode",rule.get("mode").asText());
        }
        response.putArray("outputs");
    }
    private static String ref(String column,String path)throws Invalid{
        if(column.matches("(?s).*[\\[\\]\"]+.*"))throw new Invalid(path,"此列名含有公式引用不支持的符号");
        return "["+column+"]";
    }
    static String expression(DesignFields.Input input,JsonNode rule,String path)throws Invalid{
        var when=ref(input.resolve(rule.get("when").asText(),path+".when"),path);
        var take=ref(input.resolve(rule.get("take").asText(),path+".take"),path);
        String test=rule.get("test").asText();
        var values=rule.get("values");
        String check;
        if(test.equals("empty")||test.equals("notEmpty")){
            if(!values.isEmpty())throw new Invalid(path+".values","判断空值时 values 必须为空数组");
            check="LEN(TRIM("+when+"&\"\"))"+(test.equals("empty")?"=0":">0");
        }else{
            if(values.isEmpty())throw new Invalid(path+".values","须给出分类所需的文本值");
            var cases=new ArrayList<String>();
            for(var value:values){
                String text=value.asText();
                if(text.matches("(?s).*[\\[\\]\\p{Cc}].*"))throw new Invalid(path+".values","分类值含不支持的符号");
                cases.add("EXACT("+when+"&\"\",\""+text.replace("\"","\"\"")+"\")");
            }
            check=cases.size()==1?cases.get(0):"OR("+String.join(",",cases)+")";
            if("notIn".equals(test))check="NOT("+check+")";
        }
        return "IF("+check+","+take+",0)";
    }
    static DesignProjection compile(JsonNode plan,JsonNode sources,JsonNode targets)throws Invalid{
        var program=N.objectNode().put("version",DesignProtocol.VERSION);
        var bound=N.objectNode();
        var notes=new ArrayList<String>();
        var steps=program.putArray("steps");
        var results=new LinkedHashMap<String,String>();
        var split=plan.has("primary")?N.objectNode():null;
        if(split!=null)split.putArray("keys");
        int i=0;
        for(var table:plan.get("tables")){
            String path="$.tables["+(i++)+"]",id=table.get("from").asText(),current=id;
            if(results.containsKey(id))throw new Invalid(path,"来源重复，请把同一张表的条件放在一起");
            var source=sources.get(id);
            var fields=new ArrayList<String>();
            for(var col:source.get("columns"))fields.add(col.asText());
            var input=new DesignFields.Input(id,source.path("name").asText(id),fields);
            String by=split==null?null:input.resolve(table.get("by").asText(),path+".by");
            var values=new LinkedHashMap<String,List<String>>();
            if(split!=null&&table.get("skipBlank").asBoolean()){
                String name=id+" · 分组键非空";
                steps.addObject().put("op","filter").put("from",current).put("name",name).put("column",by).put("test","notEmpty");
                current=name;
            }
            int n=0;
            for(var rule:table.get("conditions")){
                String location=path+".conditions["+n+"]",as=rule.get("as").asText().strip();
                if(fields.contains(as))throw new Invalid(location+".as","新增列不能覆盖原列「"+as+"」");
                for(var address:rule.path("at")){
                    String at=address.asText();
                    if(bound.has(at))throw new Invalid(location+".at",at+" 已分配给另一条件列");
                    String mode=targets.path(at).asText().startsWith("明细")?"rows":"sum";
                    bound.putObject(at).put("mode",mode).put("from",id).put("column",as);
                }
                String name=id+" · 条件列 "+(++n);
                steps.addObject().put("op","formula").put("from",current).put("name",name)
                        .put("expression",expression(input,rule,location)).put("as",as);
                var take=input.resolve(rule.get("take").asText(),location+".take");
                values.computeIfAbsent(take,k->new ArrayList<>()).add(as);
                current=name;
            }
            if(by!=null)notes.add(id+" 按「"+by+"」分组。");
            values.forEach((take,names)->notes.add(id+" 的「"+String.join("、",names)+"」取自「"+take+"」，不满足条件时计 0。"));
            results.put(id,current);
            if(split!=null){
                var pair=plan.get("primary").asText().equals(id)?split:split.withArray("keys").addObject();
                pair.put("from",current).put("by",by);
            }
        }
        if(split!=null&&!split.has("from"))throw new Invalid("$.primary","分组主表必须列在 tables 中");
        return new DesignProjection(program,results,split,bound,notes);
    }
}
