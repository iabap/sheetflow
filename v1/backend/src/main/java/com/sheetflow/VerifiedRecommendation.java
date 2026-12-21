package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.regex.Pattern;

/** Match only the existing choices that describe a measured reference rule.
 * A matching column alone does not establish a condition or its direction. */
final class VerifiedRecommendation {
    private VerifiedRecommendation(){}
    private record Target(String page,String label,JsonNode rule){}
    private static final Pattern SOURCE=Pattern.compile("(?<![a-zA-Z0-9])S[1-9][0-9]*(?![a-zA-Z0-9])");

    static QuestionRecommendation find(JsonNode context,JsonNode question){
        var ref=context.at("/evidence/referenceInference");
        int count=ref.path("matchingFiles").asInt();
        String prompt=question.path("question").asText("");
        var options=question.path("options");
        // This is a validated card. recommended=false denotes a missing
        // recommendation. Explicit opt-outs are preserved separately.
        if(count<2||prompt.isBlank()||!options.isArray()||options.size()<2||options.size()>6
                ||question.path("multi").asBoolean()||question.path("manualOnly").asBoolean()
                ||question.path("recommended").asBoolean()||question.path("localEvidence").asBoolean())return null;
        var targets=mentioned(context,ref,prompt,count);
        if(targets.isEmpty())return null;
        var first=targets.get(0);
        var rule=first.rule;
        String column=rule.path("column").asText(),source=rule.path("from").asText();
        if(column.isBlank()||!SOURCE.matcher(source).matches()||rule.path("by").asText("").isBlank())return null;
        var specified=SOURCE.matcher(prompt);
        while(specified.find())if(!specified.group().equals(source))return null;

        String description;
        String field="(?:"+source+")?"+Pattern.quote(compact(column));
        String expression;
        if(targets.size()==1){
            String action=switch(rule.path("mode").asText()){
                case "first"->"取值";
                case "rows"->"逐行填入";
                case "sum"->"求和";
                default->null;
            };
            if(action==null)return null;
            expression="(?:取|取自|用|填入|使用|"+action+")?"+field+"(?:"+action+")?";
            description="「"+first.label+"」按「"+column+"」"+action;
        }else{
            Target present=first,absent=targets.get(1);
            if("empty".equals(first.rule.path("fn").asText())){present=absent;absent=first;}
            if(!present.page.equals(absent.page)||present.label.equals(absent.label)
                    ||!"notEmpty".equals(present.rule.path("fn").asText())||!"empty".equals(absent.rule.path("fn").asText())
                    ||!"filteredSum".equals(rule.path("mode").asText()))return null;
            for(String key:List.of("from","by","column","where","mode"))
                if(!present.rule.path(key).equals(absent.rule.path(key)))return null;
            String where=rule.path("where").asText("");
            if(where.isBlank()||where.equals(column))return null;
            String condition=compact(where);
            String noun=condition.length()>2?condition.substring(condition.length()-2):condition;
            String value="(?:值|"+Pattern.quote(noun)+"|"+Pattern.quote(condition)+")";
            String yes=clause("(?:非空|不为空|有"+value+")",present.label);
            String no=clause("(?:为空|空白|无"+value+"|没有"+value+")",absent.label);
            expression="(?:按|根据)?(?:"+source+")?"+Pattern.quote(condition)
                    +"(?:是否为空|有无|是否有值)?(?:区分|分类|划分)?(?:"+yes+no+"|"+no+yes+")"
                    +"(?:[\\p{IsHan}&&[^不非无或另]]{0,3}(?:取|用|按|汇总))?"+field+"(?:求和|汇总)?";
            description="「"+where+"」非空计入「"+present.label+"」，为空计入「"+absent.label+"」，分别汇总「"+column+"」";
        }
        String selected=null;
        var match=Pattern.compile(expression);
        for(var option:options){
            if(!option.isTextual()||option.asText().length()>100)return null;
            if(!match.matcher(compact(option.asText())).matches())continue;
            if(selected!=null)return null;
            selected=option.asText();
        }
        String reason="本地核对了 "+count+" 份参考成品。"+description+"，逐份结果都一致。";
        return selected==null||reason.length()>180?null:new QuestionRecommendation(selected,reason);
    }

    private static String clause(String test,String label){
        return test+"(?:时|则)?(?:计入|归入|列入|算作|记为|归为|作为|填入|对应|为|→)?"+Pattern.quote(compact(label));
    }
    private static String compact(String text){
        return text.replaceAll("[\\s\\p{Z}「」“”‘’：:，,。；;]","");
    }
    private static List<Target> mentioned(JsonNode context,JsonNode ref,String prompt,int count){
        var result=new ArrayList<Target>();
        var cells=context.path("targets").fields();
        while(cells.hasNext()){
            var cell=cells.next();
            String at=cell.getKey(),description=cell.getValue().asText();
            int end=at.indexOf('!');
            if(end<1)continue;
            String label=description.replaceFirst("^(单值|明细)\\s+","").split(" / ",2)[0].replaceFirst("[：:]$","").strip();
            if(!prompt.contains(at)&&(label.length()<2||!prompt.contains(label)))continue;
            // Partial coverage elsewhere in the workbook is immaterial. Each
            // named cell needs exactly one rule checked against every file.
            JsonNode rule=null;
            for(String name:List.of("mappingCandidates","processCandidates"))for(var item:ref.path(name)){
                if(!at.equals(item.path("at").asText()))continue;
                if(item.path("filtered").asBoolean()||item.has("sortBy")||rule!=null||item.path("checkedFiles").asInt()!=count)return List.of();
                rule=item;
            }
            if(rule==null||result.size()==2)return List.of();
            result.add(new Target(at.substring(0,end),label,rule));
        }
        return result;
    }
}
