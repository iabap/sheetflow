package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.Pattern;

/** Validate each question in isolation. The UI always receives the original option text. */
record QuestionRecommendation(String option,String reason) {
    private static final List<String> CHOICES=List.of("recommendedOption","recommended_option","recommendedOptions",
            "recommended_options","recommendation","recommended");
    private static final List<String> REASONS=List.of("reason","recommendedReason","recommendationReason",
            "recommended_reason","recommendation_reason");
    private static final Pattern NO_REASON=Pattern.compile("(?i)(?:无|暂无|不确定|仅供参考|参考|按(?:照)?惯例|默认(?:选项|推荐)?|"
            +"建议|推荐|未知|无推荐|null|none|unknown|n/?a|[-—]+)[。.！!]?|"
            +"(?:暂无|没有|无|缺少|缺乏)(?:明确|充分|可靠)?(?:依据|证据).*");
    private static final Pattern STAT=Pattern.compile("(?:(?:共计?|非空|空值|不同值|匹配率|覆盖率|命中率)[:=]?)?"
            +"[0-9]+(?:\\.[0-9]+)?(?:%|行|组|条(?:记录)?|份|种|个(?:不同值|唯一值|分组|文件)?)");

    static void discard(ObjectNode object){
        object.remove(CHOICES);
        object.remove(REASONS);
    }

    static void normalize(ObjectNode question){
        var options=new ArrayList<String>();
        for(var item:question.path("options"))if(item.isTextual())options.add(item.asText().strip());
        var result=read(question,options);
        discard(question);
        if(result!=null)result.write(question);
    }

    void write(ObjectNode target){
        target.put("recommendedOption",option).put("reason",reason);
    }

    private static String reason(JsonNode item){
        for(String key:REASONS)if(item.path(key).isTextual()&&!item.get(key).asText().isBlank())
            return item.get(key).asText().strip();
        return "";
    }

    static QuestionRecommendation read(JsonNode question,List<String> options){
        if(options.isEmpty()||options.size()>6||options.size()!=question.path("options").size())return null;
        for(var raw:question.path("options"))if(!raw.isTextual()||raw.asText().strip().length()>100)return null;
        String selected=null,why=reason(question);
        for(String key:CHOICES){
            JsonNode value=question.get(key);
            if(value==null)continue;
            if("recommended".equals(key)){
                if(BooleanNode.TRUE.equals(value))continue;
                if(value.isBoolean()||value.asText("").strip().matches("(?i)true|false|0|1"))return null;
            }
            if(value.isObject()){
                if(value.has("recommended")&&!BooleanNode.TRUE.equals(value.get("recommended")))return null;
                if(why.isBlank())why=reason(value);
                JsonNode nested=null;
                for(String name:List.of("option","recommendedOption","recommended_option","value","text","label"))if(value.has(name)){
                    if(nested!=null)return null;
                    nested=value.get(name);
                }
                if(nested==null)return null;
                value=nested;
            }
            if(value.isArray()&&value.size()==1)value=value.get(0);
            if(!value.isTextual()||value.asText().length()>160)return null;
            if(value.asText().isBlank())continue;
            String match=unique(value.asText(),options);
            if(match==null||selected!=null&&!selected.equals(match))return null;
            selected=match;
        }
        if(selected==null||why.isBlank()||NO_REASON.matcher(why).matches())return null;
        return new QuestionRecommendation(selected,why.substring(0,Math.min(180,why.length())));
    }

    // An empty field can be reconsidered. An explicit opt-out or a conflicting
    // selection must not turn into a recommendation in the independent review.
    static boolean manualOnly(JsonNode question){
        var flag=question.path("recommended");
        if(flag.isBoolean()&&!flag.asBoolean()||flag.isTextual()&&flag.asText().matches("(?i)false|0"))return true;
        for(String name:CHOICES){
            var value=question.path(name);
            if(value.isObject()&&value.has("recommended")&&!value.path("recommended").asBoolean())return true;
            if(value.isArray()&&value.size()>1)return true;
        }
        return false;
    }
    static String key(String text){
        var folded=new StringBuilder();
        text.codePoints().forEach(c->folded.appendCodePoint(c>=0xff01&&c<=0xff5e?c-0xfee0:c));
        return folded.toString().replaceAll("(?U)\\s+"," ").strip()
                .replace('“','「').replace('”','」')
                .replaceAll("^「([^「」]+)」$","$1").replaceAll("^按「([^「」]+)」分组","按$1分组")
                .replaceAll("(?<=\\p{IsHan}) | (?=\\p{IsHan})","").strip();
    }

    private static String unique(String choice,List<String> options){
        String expected=key(choice),result=null;
        if(expected.isEmpty())return null;
        for(String option:options){
            String label=key(option);
            if(!label.equals(expected)&&!labelWithoutStats(label).equals(expected))continue;
            if(result!=null)return null;
            result=option;
        }
        return result;
    }

    // Numeric annotations may be omitted in the reply. Never strip a condition
    // or infer the selection from an index, a substring or the explanation.
    private static String labelWithoutStats(String label){
        int start=label.lastIndexOf('(');
        if(start<1||!label.endsWith(")"))return label;
        var stats=label.substring(start+1,label.length()-1).replace(" ","");
        for(String part:stats.split("[、,;]",-1))if(!STAT.matcher(part).matches())return label;
        return label.substring(0,start).strip();
    }
}
