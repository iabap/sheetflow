package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.DesignProtocol.Invalid;
import java.util.*;

/** Compatibility is a translation between equivalent syntaxes, never an
 * expansion of the operations allowed by the current intent. */
final class ExcelProgram {
    private ExcelProgram(){}
    private static final JsonNodeFactory N=JsonNodeFactory.instance;
    private static final Map<String,String> ALIASES=Map.ofEntries(
            Map.entry("groupby","group"),Map.entry("aggregate","group"),Map.entry("deduplicate","dedup"),
            Map.entry("if","classify"),Map.entry("calculate","calc"),Map.entry("orderby","sort"),
            Map.entry("project","select"),Map.entry("conditionalsum","conditional_sum"));
    private static void rename(ObjectNode obj,String old,String key){
        if(!obj.has(key)&&obj.has(old))obj.set(key,obj.remove(old));
    }
    static void normalize(JsonNode node,List<String> allowed){
        if(!(node instanceof ObjectNode step))return;
        rename(step,"operation","op");
        if(!step.path("op").isTextual())return;
        String op=step.get("op").asText().strip().toLowerCase(Locale.ROOT).replace("_","").replace("-","");
        op=ALIASES.getOrDefault(op,op);
        if(!allowed.contains(op)&&!("conditional_sum".equals(op)&&allowed.contains("group")&&allowed.contains("formula")))return;
        step.put("op",op);
        rename(step,"input","from");
        switch(op){
            case "ffill" -> rename(step,"columns","by");
            case "group","dedup" -> {
                rename(step,"group_by","by");rename(step,"groupBy","by");
                if(op.equals("group")){
                    rename(step,"metrics","measures");
                    for(var metric:step.path("measures"))if(metric instanceof ObjectNode m){
                        rename(m,"field","column");rename(m,"fn","aggregate");
                    }
                }
            }
            case "filter","sort","calc","classify" -> rename(step,"field","column");
            case "conditional_sum" -> {
                rename(step,"by","group_by");rename(step,"groupBy","group_by");
                for(var rule:step.path("rules")){
                    if(!(rule.path("when") instanceof ObjectNode test)||test.size()!=1)continue;
                    var field=test.fields().next();
                    if(!field.getValue().isTextual())continue;
                    var predicate=N.objectNode().put("column",field.getKey()).put("test","in");
                    predicate.putArray("values").add(field.getValue().asText());
                    ((ObjectNode)rule).set("when",predicate);
                }
            }
        }
    }
    static void expand(ObjectNode spec,List<String> allowed)throws Invalid{
        if(!spec.path("steps").isArray()||spec.path("steps").size()>40)return;
        var expanded=N.arrayNode();
        for(var entry:spec.get("steps")){
            normalize(entry,allowed);
            if(!"conditional_sum".equals(entry.path("op").asText())||!allowed.contains("group")||!allowed.contains("formula")){
                expanded.add(entry);
                continue;
            }
            String path="$.steps["+expanded.size()+"]";
            DesignProtocol.check(entry,DesignProtocol.conditionalSum(),path);
            if(expanded.size()+entry.get("rules").size()+1>40)throw new Invalid(path,"条件汇总展开后超过 40 步，请减少分类或分开处理");
            String from=entry.get("from").asText();
            var group=N.objectNode().put("op","group").put("name",entry.get("name").asText());
            group.set("by",entry.get("group_by"));
            var measures=group.putArray("measures");
            for(var rule:entry.get("rules")){
                String position=path+".rules["+measures.size()+"]";
                var when=rule.get("when");
                var calc=N.objectNode().put("when",when.get("column").asText()).put("take",rule.get("sum").asText());
                calc.set("test",when.get("test"));calc.set("values",when.get("values"));
                // Resolve derived columns later, against the engine's actual stage.
                var refs=List.of(calc.path("when").asText(),calc.path("take").asText());
                var expression=DesignProjection.expression(new DesignFields.Input(from,from,refs),calc,position);
                String name="条件汇总 · 计算 "+(expanded.size()+1);
                String temp="条件汇总值_"+(expanded.size()+1);
                expanded.addObject().put("name",name).put("from",from).put("op","formula")
                        .put("expression",expression).put("as",temp);
                measures.addObject().put("column",temp).put("aggregate","sum").put("as",rule.get("as").asText());
                from=name;
            }
            expanded.add(group.put("from",from));
        }
        spec.set("steps",expanded);
    }
    // Some JSON-only models return a bare step or put a single step in an array.
    // Never accept a regenerated multi-step program during a local correction.
    static ObjectNode localEdit(ObjectNode response,JsonNode original,int index,List<String> allowed){
        var steps=response.get("steps");
        if(response.size()==2&&response.path("version").isIntegralNumber()&&response.path("version").asInt()==1&&steps instanceof ArrayNode a){
            if(steps.size()!=1)return response;
            var fixed=a.get(0);
            // A whole unchanged program cannot repair anything.
            if(fixed.equals(original.path(index)))return response;
            response.remove("steps");response.set("step",fixed);
        }else if((response.has("op")||response.has("operation"))&&!response.has("step")){
            var step=response;
            response=N.objectNode().put("version",1);
            response.set("step",step);
        }
        normalize(response.get("step"),allowed);
        return response;
    }
}
