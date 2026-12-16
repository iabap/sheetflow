package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.SourceProfiler;
import java.util.*;
import java.util.regex.Pattern;

/** The clicked choice, any free-text correction, and the available grouping
 * keys have different provenance. Never turn the question or its unselected
 * options into user instructions. */
record GroupingDecision(ObjectNode conflict, ObjectNode decision, String selected, String correction) {
    private static final JsonNodeFactory N=JsonNodeFactory.instance;
    private static final String ORIGINAL="countMatch", LINKED="sharedKey", REPEAT="repeat";
    private static String label(JsonNode conflict,String kind){
        return kind.equals(REPEAT)?conflict.at("/repeat/option").asText():ExcelSkills.option(conflict.get(kind));
    }
    static GroupingDecision read(ObjectNode context,ObjectNode conflict,String supplement,String clickedLast){
        if(conflict!=null)for(var value:context.path("已确认口径")){
            if(!(value instanceof ObjectNode decision)||!ExcelSkills.question(conflict).equals(value.path("question").asText()))continue;
            String answer=decision.path("answer").asText();
            for(String key:List.of(ORIGINAL,LINKED,REPEAT)){
                if(!conflict.has(key))continue;
                String option=label(conflict,key);
                if(!answer.equals(option)&&!answer.startsWith(option+"、"))continue;
                String custom=answer.equals(option)?"":answer.substring(option.length()+1).strip();
                // An explicit change on the recovery card comes after the
                // previous supplement, even if that supplement is retained.
                boolean replaced=option.equals(clickedLast)&&custom.isEmpty();
                String note=replaced?"":(custom+"\n"+supplement).strip();
                return new GroupingDecision(conflict,decision,key,note);
            }
            return new GroupingDecision(conflict,decision,"",(answer+"\n"+supplement).strip());
        }
        return new GroupingDecision(conflict,null,"","");
    }
    boolean hasCorrection(){return decision!=null&&!correction.isBlank();}
    ObjectNode review(){
        var info=N.objectNode().put("previous",selected).put("correction",correction);
        for(String kind:List.of(ORIGINAL,LINKED))info.set(kind,conflict.get(kind));
        if(conflict.has(REPEAT)){
            ObjectNode link=conflict.get(REPEAT).deepCopy();
            info.set("link",link.without("option"));
        }
        return info;
    }
    JsonNode key(String kind){
        if(kind.equals(REPEAT)&&conflict.has(REPEAT)){
            ObjectNode result=conflict.get(ORIGINAL).deepCopy();
            result.set(REPEAT,conflict.get(REPEAT));
            return result;
        }
        return kind.equals(ORIGINAL)||kind.equals(LINKED)?conflict.get(kind):null;
    }

    // The model may *identify* a request to repeat rows. It cannot grant
    // permission for it. Ambiguous or negative directions need an explicit click.
    private static final Pattern NO_COPY=Pattern.compile("不(?:能|要|可|允许|应|必|得|用)|不[^，。；\\n]{0,10}(?:重复|复制|跨组|共用|共享|复用|分给多|多次)|禁止|拒绝|取消|避免|无需|去重|仅一|只(?:保留|列|显示|能|允许|算)|[？?]|\\b(?:no|not|never|without)\\b",Pattern.CASE_INSENSITIVE);
    private static final Pattern COPY=Pattern.compile("重复(?:列|显|填|展|分|用|使|出|带|附|放|打印|生成)|(?:每|各|都|均|全部|分别).{0,14}(?:相同|一样|同一|复制)|(?:共享|共用|复用|复制).{0,8}(?:明细|记录|数据)|(?:明细|记录|数据).{0,8}(?:共享|共用|复用|复制|重复|一样|相同)|\\b(?:repeat|copy|duplicate)\\b",Pattern.CASE_INSENSITIVE);
    String resolve(JsonNode change){
        if(!hasCorrection())return selected;
        String kind=change.path("choice").asText("keep");
        String quote=change.path("quote").asText("").strip();
        boolean grounded=!quote.isEmpty()&&correction.contains(quote);
        if(kind.equals("custom"))return grounded?"custom":"unclear";
        if(kind.equals("unclear"))return "unclear";
        if(kind.equals(REPEAT)){
            if(!conflict.has(REPEAT)||NO_COPY.matcher(correction).find())return "unclear";
            return grounded&&COPY.matcher(quote).find()?REPEAT:"unclear";
        }
        if(kind.equals(LINKED)||kind.equals(ORIGINAL)){
            var candidate=conflict.get(kind);
            if(grounded&&(quote.contains(candidate.get("column").asText())||
                    quote.matches("(?s).*(?<![0-9])"+candidate.get("groups").asInt()+"\\s*(组|份|封|个文件).*")))return kind;
            return "unclear";
        }
        if(selected.equals(REPEAT)&&NO_COPY.matcher(correction).find())return "unclear";
        return selected;
    }
    void recommend(SourceProfiler.GroupCoverage coverage,ObjectNode context){
        if(coverage.groups()!=conflict.at("/countMatch/groups").asInt()||coverage.extraRows()<1)return;
        if(NO_COPY.matcher(correction).find()||NO_COPY.matcher(context.path("instructions").asText()).find())return;
        for(var request:context.path("用户要求"))if(NO_COPY.matcher(request.asText()).find())return;
        String reason="若要保留 "+coverage.groups()+" 份并列出全部关联明细，"+coverage.linkedRows()
                +" 行非空键明细均可匹配。跨组会多列 "+coverage.extraRows()+" 行，不能跨文件直接求和。";
        if(coverage.emptyGroups()>0)reason+=coverage.emptyGroups()+" 组没有匹配明细。";
        conflict.put("reason",reason);
    }
    ObjectNode correctionResult(String kind,JsonNode review){
        if(decision==null||kind.equals(selected)||kind.equals("unclear"))return null;
        // A specific alternative (including cancellation) supersedes the old
        // choice in later model calls and in the saved instructions.
        String answer=kind.equals("custom")?review.path("quote").asText().strip():label(conflict,kind);
        var change=N.objectNode().put("question",ExcelSkills.question(conflict))
                .put("previous",decision.path("answer").asText()).put("answer",answer);
        decision.put("answer",answer);
        return change;
    }
    ObjectNode recovery(String kind){
        if(decision==null||conflict==null)return null;
        var out=N.objectNode().put("question",ExcelSkills.question(conflict));
        var options=out.putArray("options");
        for(String next:List.of(REPEAT,LINKED,ORIGINAL)){
            if(!conflict.has(next)||next.equals(kind))continue;
            if(next.equals(ORIGINAL)&&!kind.equals(LINKED))continue;
            options.add(label(conflict,next));
        }
        if(conflict.has("reason")&&!kind.equals(REPEAT)&&!kind.equals("unclear"))
            out.put("recommendedOption",label(conflict,REPEAT)).set("reason",conflict.get("reason"));
        return options.isEmpty()?null:out;
    }
}
