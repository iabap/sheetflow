package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.util.*;

/** Request-local continuation budget. Only instructions cross the boundary, never trial results. */
record MidflightCheckpoint(String engine, int round, JsonNode saved) {
    static final int MAX_CHECKPOINT_ROUNDS=3;
    static final String SINGLE="不按该列拆分（改为导出单个工作簿）";
    static final String JOIN="两表按当前键关联存在多对多匹配，会重复放大明细行数，应如何处理？";
    static final String ALLOW_JOIN="允许一对多/多对多关联并保留全部匹配行";
    static MidflightCheckpoint read(String engine,boolean enabled,JsonNode value){
        if(enabled&&(value.isMissingNode()||value.isNull()))return new MidflightCheckpoint(engine,0,MissingNode.getInstance());
        var n=value.path("round");
        if(enabled&&engine.equals(value.path("engine").asText())&&n.isIntegralNumber()&&n.canConvertToInt()
                &&n.asInt()>=1&&n.asInt()<=MAX_CHECKPOINT_ROUNDS)
            return new MidflightCheckpoint(engine,n.asInt(),value);
        return new MidflightCheckpoint(engine,MAX_CHECKPOINT_ROUNDS,MissingNode.getInstance());
    }
    boolean canPause(){return round<MAX_CHECKPOINT_ROUNDS;}
    ObjectNode next(){return JsonNodeFactory.instance.objectNode().put("engine",engine).put("round",round+1);}
    static ObjectNode card(ObjectMapper json,ArrayNode questions)throws IOException{
        var card=json.createObjectNode().put("mode","clarify").put("message","方案在核验中遇到需要确认的规则，选择后将从当前进度继续完成。");
        card.set("questions",questions);
        return (ObjectNode)FlowAssistant.validate(json,card.toString());
    }
    static ArrayNode question(ArrayNode questions,String label,String... choices){
        var options=questions.addObject().put("id","q_progress_"+(questions.size()+1)).put("question",label).put("multi",false).putArray("options");
        for(var choice:choices)options.add(choice);
        return options;
    }
    static void calculation(ArrayNode questions,String code,String step){
        switch(code){
            case "JOIN_CONFIRMATION" -> question(questions,JOIN,ALLOW_JOIN,"先按关联键汇总去重后再一对一关联","两张表各自展示，不进行关联");
            case "EMPTY_FILTER_0_ROWS" -> question(questions,"筛选条件将「"+step+"」筛成 0 行，请确认如何调整？",
                    "取消该筛选条件，保留全部数据","改用其他筛选值（请在下方补充真实编码）");
            case "GROUP_INVALID_NUMBER","INVALID_NUMBER" -> question(questions,"数值计算或汇总列包含空值或非数字，应如何处理这些行？",
                    "先筛选排除空值或非数字行后再计算","用公式将空值视为 0 后再计算");
        }
    }
    private static int similarity(String column,String field){
        String a=column.toLowerCase(Locale.ROOT),b=field.toLowerCase(Locale.ROOT);
        int common=(int)a.codePoints().distinct().filter(c->b.indexOf(c)>=0).count();
        return (a.contains(b)||b.contains(a)?1000:0)+100*common/Math.max(1,Math.max(a.length(),b.length()));
    }
    static void missing(ArrayNode questions,String input,String field,List<String> columns,boolean delivery){
        var options=question(questions,"「"+input+"」找不到列「"+field+"」，请从实际列名中选择对应列（或在下方补充计算口径）：");
        columns.stream().sorted(Comparator.comparingInt((String c)->similarity(c,field)).reversed()).limit(5).forEach(options::add);
        if(delivery)options.add("跳过该位置，保持原样");
    }
    static void split(ArrayNode questions,String input,String by,List<String> columns,Set<String> numeric){
        var options=question(questions,"分文件需要把「"+input+"」对应到「"+by+"」，该表应使用哪一列匹配？");
        columns.stream().sorted(Comparator.comparingInt((String c)->c.matches("(?i).*(id|号|名称|编码|代码|姓名).*")?0:
                numeric.contains(c)||c.matches(".*(金额|数量|单价|总计|余额).*")?2:1)
                .thenComparingInt(c->-similarity(c,by))).limit(5).forEach(options::add);
        options.add(SINGLE);
    }
}
