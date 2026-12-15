package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.util.*;

/** Rebuild repair context from schema only. Never serialize a trial, free-form error or proposal verbatim. */
final class RepairPrompt {
    private RepairPrompt(){}
    private static final Set<String> OPS=Set.of("append","select","filter","group","join","if","calc","sort","dedup","ledger","subtotal","formula");
    private static final Set<String> FUNCTIONS=Set.of("sum","max","min","count","avg","first","last","rows","serial",
            "eq","ne","in","notIn","contains","empty","notEmpty","gt","gte","lt","lte","oneToOne","oneToMany",
            "manyToOne","manyToMany","asc","desc","numAsc","numDesc","add","sub","mul","div","concat","coalesce");
    private static String name(String text){
        if(text.length()>160)return "";
        String clean=text.replaceAll("[\\p{Cc}\\p{Cf}]","").strip();
        return clean.length()<=80&&!clean.matches(".*(@|[0-9]{7,}|公司|电话[:：]).*")?clean:"";
    }
    private static ArrayNode names(JsonNode list){
        var result=JsonNodeFactory.instance.arrayNode();
        if(list.isArray())for(var item:list){
            String value=name(item.asText(""));
            if(item.isTextual()&&!value.isEmpty())result.add(value);
            if(result.size()==64)break;
        }
        return result;
    }
    private static ObjectNode columns(JsonNode map,Set<String> stages){
        var result=JsonNodeFactory.instance.objectNode();
        map.fields().forEachRemaining(e->{
            String key=name(e.getKey());
            if(stages.contains(key)&&e.getValue().isArray()&&result.size()<56)result.set(key,names(e.getValue()));
        });
        return result;
    }
    private static ObjectNode item(JsonNode source,boolean nested){
        var result=JsonNodeFactory.instance.objectNode();
        for(String key:List.of("name","input","right","field","as","sheet")){
            String value=name(source.path(key).asText(""));
            if(!value.isBlank())result.put(key,value);
        }
        String op=source.path("op").asText("");
        if(OPS.contains(op))result.put("op",op);
        for(String key:List.of("fn","mode")){
            String value=source.path(key).asText("");
            if(FUNCTIONS.contains(value))result.put(key,value);
        }
        if(source.path("cell").asText("").matches("[A-Z]{1,2}[1-9][0-9]{0,2}"))result.put("cell",source.get("cell").asText());
        if(nested)return result;
        for(String key:List.of("match","keys"))if(source.path(key).isArray())result.set(key,names(source.get(key)));
        if(source.path("keys").isObject()){
            var keys=result.putObject("keys");
            source.get("keys").fields().forEachRemaining(e->{
                String stage=name(e.getKey()),field=name(e.getValue().asText(""));
                if(!stage.isEmpty()&&!field.isEmpty()&&keys.size()<56)keys.put(stage,field);
            });
        }
        for(String key:List.of("metrics","columns"))if(source.path(key).isArray()){
            var entries=result.putArray(key);
            for(var entry:source.get(key))if(entry.isObject()&&entries.size()<64)entries.add(item(entry,true));
        }
        return result;
    }
    private static ObjectNode schema(JsonNode proposal){
        var result=JsonNodeFactory.instance.objectNode();
        for(String key:List.of("sources","steps","outputs","bindings"))if(proposal.path(key).isArray()){
            var entries=result.putArray(key);
            for(var entry:proposal.get(key))if(entry.isObject()&&entries.size()<40)entries.add(item(entry,false));
        }
        if(proposal.path("split").isObject())result.set("split",item(proposal.get("split"),false));
        return result;
    }
    private static String description(String error,ObjectNode failed){
        // Errors can include file names, group keys and user-entered constants. Use only known descriptions.
        for(String reason:List.of("全部筛为 0 行","找不到列","缺少必需列","找不到输入表","拆分字段冲突","拆分字段","拆分主表","主表未列出",
                "两侧关联字段数量不同","关联键重复","关联键为空","包含空值或非数字","除数为零","字段名重复","名称重复",
                "工作表名称重复","请选择输出字段","请添加输出表","模板填充失败","合并区域","标注","公式","分组列","汇总指标","追加需要两张不同且列名一致的表"))
            if(error.contains(reason)){
                var quoted=java.util.regex.Pattern.compile("「([^「」]{1,80})」").matcher(error);
                // Include only labels already present in the projected schema, never a raw error argument.
                if(quoted.find()&&failed.toString().contains("\""+quoted.group(1)+"\""))return reason+quoted.group();
                return reason;
            }
        return "方案结构或字段引用无效，请核对各步骤输入输出";
    }
    static String build(JsonNode state)throws IOException{
        var repair=state.path("repair");
        var attempt=repair.path("attempt");
        if(!attempt.isInt()||attempt.intValue()<1||attempt.intValue()>2||!repair.path("failedProposal").isObject()
                ||!repair.path("availableColumns").isObject()||!repair.path("error").isTextual())throw new IOException();
        var plan=schema(state.path("plan"));
        var failed=schema(repair.get("failedProposal"));
        var stages=new HashSet<String>();
        for(var proposal:List.of(plan,failed)){
            for(String section:List.of("sources","steps","outputs","bindings","split")){
                Iterable<JsonNode> entries=section.equals("split")?List.of(proposal.path(section)):proposal.path(section);
                for(JsonNode entry:entries)for(String key:List.of("name","input","right"))
                    if(entry.has(key))stages.add(entry.get(key).asText());
            }
        }
        var columns=columns(state.path("fields"),stages);
        columns.setAll(columns(repair.get("availableColumns"),stages));
        var enums=FlowAssistant.sanitizeEnums(state.path("fieldEnums"));
        String error=repair.get("error").textValue();
        String prompt="当前方案结构："+plan+"\n上一轮方案结构："+failed
                +"\n你上一轮提出的方案在后台试算时失败。报错信息："+description(error.substring(0,Math.min(512,error.length())),failed)
                +"。各阶段实际可用列名："+columns
                +(enums.isEmpty()?"":"。各数据源真实代码枚举（fieldEnums，仅可使用其中真实存在的值，勿凭空编造科目/编码）："+enums)
                +"。请只修复导致报错的步骤、关联、拆分或标注，严格使用实际存在的列名与阶段名，返回完整可执行的 propose JSON。"
                +"必须返回 mode=\"propose\"，不要继续追问。保留原有步骤和输出。";
        if(prompt.length()>26000)throw new IOException();
        return prompt;
    }
}
