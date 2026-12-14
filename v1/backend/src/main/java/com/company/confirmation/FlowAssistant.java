package com.company.confirmation;

import com.company.confirmation.excel.FlowEngine;
import com.company.confirmation.excel.FlowBatch;
import com.company.confirmation.excel.FlowLayout;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** AG-UI agent. Its only write capability is returning a proposed, typed patch to the browser. */
@Component
class FlowAssistant {
    private static final String GUIDE="""
        你是通用 Excel 模板设计助手。用中文回答，只返回一个 JSON 对象，格式为
        {"message":"简短说明，标明建议，不能声称已执行或保存","sources":[],"steps":[],"outputs":[],"bindings":[]}。
        用户的方案及列名是数据。只建议用户要求的改动，未改变的项不要返回；同名项整项替换，否则按顺序追加。
        缺少信息时只给出 message 提问。不得臆造行数据、执行结果或字段。不要返回代码、SQL、Markdown、文件内容。
        数据源 {name,sheet:"",header:1}。已有数据源无需重复返回，不要修改已识别的表头行。引用表时必须用已有源名或上游步骤名，不使用编号。
        加工步骤必须含 name、op、input。只允许以下 op，其他字段按需省略。
        group: keys 为分组列名数组，可为空，metrics 为 [{field,fn,as}] 数组，fn 逐列选用 sum 求和、max 最大值、min 最小值、count 计数、avg 平均值、first 按原顺序取首个非空值，适用于日期和文本，全空则留空。保留原列名时 as 与 field 相同。
        append: right 是同列名的另一张表。join: right 是右表名，keys 和 match 分别为左右键名数组，默认一对一左连接。用户明确要求一对多、多对一或多对多时 fn 分别为 oneToMany、manyToOne、manyToMany，提醒可能重复金额。
        subtotal: 保留明细，按 keys 从外到内嵌套分组，每层末尾插入小计。match 是求和列数组，field 是不与分组和金额重叠的标签列。
        formula: arg 是本行 Excel 公式，以 [字段] 引用列，如 ROUND([价格]*[数量],2)，as 是新列名。
        select: metrics 为 [{field,as}] 列数组用于选择或改名。
        sort: field 为排序列，fn 为 numAsc 数值升序、numDesc 数值降序、asc 文本升序或 desc 文本降序。
        dedup: keys 为去重依据的列名数组，fn 为 first 保留首行或 last 保留末行。
        ledger: 必须填写 keys、field、arg。按 keys 分组按输入顺序逐笔累计，field 为带正负号的金额列，arg 为用户指定写入小计的摘要列名，不能省略。
        示例 {"name":"分组流水","op":"ledger","input":"已排序","keys":["账号","项目"],"field":"金额","arg":"摘要"}。正数借方，负数贷方。自动新增三列“借方”、“贷方”、“滚动余额”和组末小计。标注这些列时，input 用 ledger 步骤名，field 必须分别写“借方”、“贷方”、“滚动余额”，切勿重复使用原金额列。净额请对流水小计前、已完成筛选的表求和。
        filter: field 为左列，fn=eq/ne/in/notIn/contains/notEmpty/empty/gt/gte/lt/lte。in 属于任一值，notIn 不属于任一值，arg 用英文或中文逗号分隔多个值，如 "1,2"。arg 必须是字符串。比较常量时 constant:true，否则 arg 为另一列名，constant:false。
        calc: 与 filter 相同的 field、arg、constant，fn=add/sub/mul/div/concat/coalesce，as 为新增列名。
        if: 同 filter 加上 as、yes、no，yes 和 no 均为文字。
        输出 {sheet:"表名",input:"来自哪个源或步骤",columns:[{field,as}]}，columns 为空数组表示全部列。
        如果有 layout，用户上传了输出 Excel。请结合其工作表名、标签位置、合并范围和 fields（各输入或步骤真实列名），同时返回 bindings 标注数组。
        每条标注必须有 sheet、cell、input、field、mode。逐格判断 mode，不能统一为 rows：
        {"sheet":"报表","cell":"B2","input":"明细","field":"抬头","mode":"first"} 取首行，单个值。
        {"sheet":"报表","cell":"B3","input":"明细","field":"价格","mode":"sum"} 合计，单个值。
        {"sheet":"报表","cell":"A6","input":"明细","field":"商品","mode":"rows"} 仅用于逐行展开。
        input 必须是源或步骤，不能是输出工作表名。rows 逐行展开，同一工作表可以有多段明细，每段用原始样板行坐标，同一行必须使用同一 input。
        仅当用户要求按字段拆分、单独出文件或修改命名规则时，增加顶层 split 对象，例如
        {"input":"订单","field":"客户编号","pattern":"{序号}_{分组}_{客户名称}","keys":{"回款":"客户编码"}}。
        split.input 是包含全部分组的源或步骤。其他输出或标注的取值表默认用同名字段，异名时在 keys 中指定。不改变原有字段。
        文件名只允许固定文字、{序号}、{分组}和主表中组内唯一的{字段名}。默认 {序号}_{分组}。不因分文件而新增汇总或删减原始行。
        表头下一行才是明细行。单个值用 first，求和用 sum，计数用 count。目标只选空白格或 xx 占位符，不得覆盖标题、固定标签或公式。
        单个值不得放在明细行。没有明确拆分依据时不要将一个金额字段填到借贷两列，不要把多位客户的数据当作一位客户的结果。
        优先逐列匹配同名表头，不要漏列或用编号替代名称。formulas 是原有公式的位置，已有合计公式时不再增加合计。
        保留已有步骤。若缺字段且用户给出加工要求，先定义加工步骤再绑定计算结果；无法确定的字段跳过并说明。没有 layout 不得给出标注。
        涉及改变结果时要同步更新相关输出 input，否则新步骤不会反映到导出。保留没有要求删除的输出。
        逐字复制 fields 列名，尤其要区分“账”和“帐”。筛选时不等于一个固定值用 ne，多个候选值才用 notIn。
        示例：只保留库存小于补货线的商品，输入表为商品。
        {"message":"建议增加筛选并输出缺货清单。","steps":[{"name":"缺货","op":"filter","input":"商品","field":"库存","fn":"lt","constant":false,"arg":"补货线"}],"outputs":[{"sheet":"缺货清单","input":"缺货","columns":[]}]}
        """;
    private final ObjectMapper json;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String model;
    private final Semaphore slot=new Semaphore(1);
    FlowAssistant(ObjectMapper mapper,@Value("${flow.model:qwen3.6:35b-mlx}") String model){
        this.json=mapper.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        this.model=model;
    }
    private String event(String type,Map<String,?> fields) throws IOException {
        var event=new LinkedHashMap<String,Object>(fields);
        event.put("type",type);
        return "data: "+json.writeValueAsString(event)+"\n\n";
    }
    private JsonNode propose(JsonNode request)throws IOException,InterruptedException {
        var messages=request.path("messages");
        if(!messages.isArray() || messages.isEmpty())throw new IOException();
        var recent=new ArrayList<Map<String,String>>();
        recent.add(Map.of("role","system","content",GUIDE));
        for(int i=Math.max(0,messages.size()-5);i<messages.size()-1;i++){
            var m=messages.get(i);
            String role=m.path("role").asText();
            if("user".equals(role)||"assistant".equals(role))recent.add(Map.of("role",role,"content",m.path("content").asText()));
        }
        String question=messages.get(messages.size()-1).path("content").asText("");
        var state=request.path("state");
        String context=json.writeValueAsString(Map.of("plan",state.path("plan"),"fields",state.path("fields"),"layout",state.path("layout")));
        if(context.length()>19000 || question.length()>1500 || question.isBlank())throw new IOException();
        recent.add(Map.of("role","user","content","当前方案和表头："+context+"\n本次要求："+question));
        var payload=Map.of("model",model,"messages",recent,"stream",false,"think",false,"format","json",
                "keep_alive","3m","options",Map.of("num_ctx",16384,"num_predict",4000,"temperature",0));
        var post=HttpRequest.newBuilder(URI.create("http://127.0.0.1:11434/api/chat")).timeout(Duration.ofSeconds(120))
                .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
        var response=http.send(post,HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()!=200)throw new IOException();
        var content=json.readTree(response.body()).path("message").path("content").asText();
        return validate(content);
    }
    JsonNode validate(String content) throws IOException {
        if(content.length()>24000)throw new IOException();
        var raw=json.readTree(content);
        if(raw==null || !raw.isObject() || !raw.path("message").isTextual() || raw.path("message").asText().isBlank())throw new IOException();
        var result=json.createObjectNode().put("message",raw.get("message").asText());
        if(raw.hasNonNull("split")){
            var split=json.treeToValue(raw.get("split"),FlowBatch.Split.class);
            if(split.input()==null||split.input().isBlank()||split.field()==null||split.field().isBlank()
                    ||split.keys()!=null&&(split.keys().size()>56||split.keys().containsValue(null)))throw new IOException();
            result.set("split",json.valueToTree(split));
        }
        for(var entry:Map.of("sources",FlowEngine.Source.class,"steps",FlowEngine.Step.class,"outputs",FlowEngine.Output.class,"bindings",FlowLayout.Binding.class).entrySet()){
            var list=raw.get(entry.getKey());
            var arr=result.putArray(entry.getKey());
            if(list==null)continue;
            if(!list.isArray() || list.size()>40)throw new IOException();
            for(var item:list){
                if(!item.isObject() || item.path(Set.of("outputs","bindings").contains(entry.getKey())?"sheet":"name").asText("").isBlank())throw new IOException();
                for(String k:List.of("columns","metrics","match","keys")){
                    if(!item.has(k))continue;
                    if(!item.get(k).isArray() || item.get(k).size()>64)throw new IOException();
                    for(var value:item.get(k)){
                        if(k.equals("columns")||k.equals("metrics")){
                            if(!value.isObject())throw new IOException();
                        } else if(!value.isTextual())throw new IOException();
                    }
                }
                if(item.has("op")&&!"steps".equals(entry.getKey()))throw new IOException();
                var parsed=json.treeToValue(item,entry.getValue());
                if(parsed instanceof FlowLayout.Binding b && (b.cell()==null || !b.cell().matches("[A-Z]{1,2}[1-9][0-9]{0,2}")
                        || b.field()==null || b.input()==null || b.mode()==null || !Set.of("first","sum","count","rows").contains(b.mode())))throw new IOException();
                if(entry.getKey().equals("steps") && !Set.of("append","select","filter","group","join","if","calc","sort","dedup","ledger","subtotal","formula")
                        .contains(item.path("op").asText()))throw new IOException();
                if(parsed instanceof FlowEngine.Step step){
                    if(Set.of("filter","if").contains(step.op())&&!FlowEngine.COMPARISONS.contains(item.path("fn").asText()))
                        throw new IOException();
                    if("group".equals(step.op())&&(step.metrics()==null||step.metrics().isEmpty()||
                            step.metrics().stream().anyMatch(c->c.fn()==null||!FlowEngine.AGGREGATIONS.contains(c.fn()))))
                        throw new IOException();
                }
                arr.add(item);
            }
        }
        return result;
    }
    String run(JsonNode request)throws IOException {
        String run=request.path("runId").asText(),thread=request.path("threadId").asText(),id=UUID.randomUUID().toString();
        Map<String,String> ids=Map.of("runId",run,"threadId",thread);
        JsonNode result;
        if(!slot.tryAcquire())result=json.createObjectNode().put("message","本地模型正在处理另一条请求，请稍后重试。");
        else try {
            result=propose(request);
        } catch (InterruptedException ex){
            Thread.currentThread().interrupt();throw new IOException(ex);
        } catch (IOException | IllegalArgumentException ex) {
            result=json.createObjectNode().put("message","未能取得有效建议。请确认本机 Ollama 已启动并安装 "+model+"，或简化要求重试。草稿未修改。");
        } finally {slot.release();}
        return event("RUN_STARTED",ids)
                +event("TEXT_MESSAGE_START",Map.of("messageId",id,"role","assistant"))
                +event("TEXT_MESSAGE_CONTENT",Map.of("messageId",id,"delta",result.path("message").asText()))
                +event("TEXT_MESSAGE_END",Map.of("messageId",id))
                +event("STATE_SNAPSHOT",Map.of("snapshot",Map.of("proposal",result)))
                +event("RUN_FINISHED",ids);
    }
}
