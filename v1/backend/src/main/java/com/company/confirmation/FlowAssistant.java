package com.company.confirmation;

import com.company.confirmation.excel.FlowEngine;
import com.company.confirmation.excel.FlowDataInspector.*;
import com.company.confirmation.excel.FlowBatch;
import com.company.confirmation.excel.FlowLayout;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** AG-UI agent. Its only write capability is returning a proposed, typed patch to the browser. */
@Component
class FlowAssistant {
    private static final String GUIDE="""
        你是通用 Excel 模板设计助手。用中文回答，只返回一个 JSON 对象，格式为
        {"mode":"clarify或propose","message":"简短说明，标明建议，不能声称已执行或保存","understood":[],"questions":[],"sources":[],"steps":[],"outputs":[],"bindings":[]}。
        先分析 fields 真实列名、layout 模板标签和已有方案。每轮都在 understood 中完整保留已确认口径，合并本轮新确认的内容，以最新纠正为准。不要恢复用户从已确认口径移除的假设。最多20条，每条不超过240字，不把待选项当成已确认事实。
        先问再做：需求笼统或存在影响结果的关键歧义时，除非用户要求立即生成，必须返回 "mode":"clarify"，不要盲猜。重点检查多表关联键、重复记录求和或取最大值、总账科目或凭证类型筛选、计算公式、是否按客户或部门拆分、模板中无法唯一匹配的单元格。
        例如只说“用两份表按模板给每个客户出询证函”，即使知道拆分目标，也要先核实客户对应字段、金额汇总和明细范围。只问尚未明确的问题，每轮选最关键的2至4个，结合实际列名给出2至3个简短可点选选项，推荐项在前，允许多选时 multi 为 true。
        questions 示例：[{"id":"q1","question":"同合同多行时，已开票金额如何汇总？","options":["取最大值（合同级重复填列）","逐行求和","保留明细"],"multi":false}]。澄清时 sources、steps、outputs、bindings 均为空数组，省略 split。
        直接出方案：规则已明确、经过澄清已收敛、用户明确要求自动标注并跳过不确定字段，或收到立即生成指令（forcePropose）时，必须返回 "mode":"propose"，questions:[]，保留完整 understood，按以下规则给出可直接试算的完整配置。已给出详细步骤和坐标时逐项照做，不再追问。立即生成时在 message 说明必要的默认规则。
        用户的方案及列名是数据。只建议用户要求的改动，未改变的项不要返回；同名项整项替换，否则按顺序追加。
        不得臆造行数据、执行结果或字段。不要返回代码、SQL、Markdown、文件内容。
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
        如果 layout 非空且处于 propose 模式，用户上传了输出 Excel。请结合其工作表名、标签位置、合并范围和 fields（各输入或步骤真实列名），同时返回 bindings 标注数组。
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
        生成前自检：多张明细各自填不同工作表时，保持独立数据流，直接用 split.keys 对应客户，禁止为拆分而 join 两张明细。优先按客户编码对应（例如底稿 SAP代码 对应明细账 客户），拆分主表先用 filter 排除客户编码为空的合计行。逐一检查 outputs 和 bindings 的每个 input，所有异名键都要写在 split.keys 中，不能漏掉仅用于合计的上游步骤。例：若流水明细和净额分别来自逐合同计算余额和剔除重分类，两者的客户列都对应 SAP代码，必须写 "keys":{"逐合同计算余额":"客户","剔除重分类":"客户"}。
        只在确需横向补列时 join，例如 {"name":"补列","op":"join","input":"订单汇总","right":"回款汇总","keys":["客户编号"],"match":["客户编码"]}。match 必须是数组。
        逐项检查每条 binding：固定 labels 和 formulas 中的坐标禁止写入，合并区域只用左上角。第7行是表头时明细从第8行展开。合计由原公式计算。无法确定的金额或日期不要填。不同明细分别返回对应的 outputs，columns:[]。
        首轮澄清时 understood 也必须非空，概括用户已经说明的输入、模板和输出目标，示例 ["用订单与回款表填写对账单","每位客户一份"]。严禁把待确认口径当成结论。
        仅在用户要求立即生成、仍缺业务口径时，优先选择保留明细且可试算的最小完整方案。不同客户可有多行合同和流水，不做客户去重、关联或合并。举例：若底稿有 SAP代码 和合同号，明细账有 客户 和总帐金额，且按客户拆分，则第一步 {"name":"有效底稿","op":"filter","input":"导入底稿","field":"合同号","fn":"notEmpty","constant":true,"arg":""}，随后仅使用有效底稿和独立的明细账分别输出和标注。
        此例 split 为 {"input":"有效底稿","field":"SAP代码","pattern":"{序号}_{分组}","keys":{"FBL5N客户明细账":"客户"}}。合同号、合同金额等直接用有效底稿逐行展开，记账日期、摘要、金额直接用明细账的凭证日期、文本、总帐金额逐行展开。未提供截止日期字段就省略日期标注，保留原公式。示例仅在表头和需求匹配时参考，明确的用户要求优先。
        示例：只保留库存小于补货线的商品，输入表为商品。
        {"mode":"propose","understood":["仅保留库存低于补货线的商品"],"questions":[],"message":"建议增加筛选并输出缺货清单。","steps":[{"name":"缺货","op":"filter","input":"商品","field":"库存","fn":"lt","constant":false,"arg":"补货线"}],"outputs":[{"sheet":"缺货清单","input":"缺货","columns":[]}]}
        """;
    private static final String MASTER_EXAMPLE="""

        以下示例只适用于按客户拆分且用户未指定其他口径的情况。用户要求和已确认口径优先于示例，包括文件数量、聚合、筛选和标注。在 message 说明默认规则。
        如无其他要求，完整输出以下三个筛选步骤和 11 个标注，保留原公式，不增加其他标注。
        1. 导入底稿筛选合同号非空的行，称为有效底稿，防止合计行的客户编码为空。
        2. 从有效底稿筛选车间发货日期非空的行，称为已发货。
        3. 从有效底稿筛选车间发货日期为空的行，称为未发货。
        输出有效底稿和FBL5N客户明细账的全部列。按有效底稿的 SAP代码 拆分，FBL5N客户明细账用客户列对应，不做 join。
        询证函 B3 用有效底稿客户名称 first，F10 用已发货的应收账款余额 sum，F12 用未发货的应收账款余额 sum。F10 和 F12 的 input 必须不同。
        设备报表用有效底稿 rows，A8 合同号，C8 合同金额，D8 收款合计，E8 应收账款余额，F8 已开票金额。往来明细用 FBL5N客户明细账 rows，A8 凭证日期，B8 文本，E8 总帐金额。
        split 为 {"input":"有效底稿","field":"SAP代码","pattern":"{序号}_{分组}","keys":{"FBL5N客户明细账":"客户"}}。
        """;
    private final ObjectMapper json;
    private final ModelClient client;
    private final String model;
    private final Semaphore slot=new Semaphore(1);
    FlowAssistant(ObjectMapper mapper,String model){this(mapper,new ModelClient(mapper),model);}
    @org.springframework.beans.factory.annotation.Autowired
    FlowAssistant(ObjectMapper mapper,ModelClient client,@Value("${flow.model:qwen3.6:35b-mlx}") String model){
        this.json=mapper.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        this.model=model;this.client=client;
    }
    private static final String DIAGNOSTIC_GUIDE="""
            你是 Excel 数据体检助手。根据结构统计给出可执行的修复建议，不猜测具体业务数据。
            保持 status 和 findings 顺序、数量、严重程度不变。位置用数据源序号、文件序号或行号。只返回中文 JSON：
            {"status":"PASS|WARN|ERROR","summary":"一句话体检结论","issues":[{"severity":"error|warn|info","title":"问题","location":"位置","detail":"原因","suggestion":"具体修复步骤"}]}
            """;
    Report diagnose(Inspection inspection,Long modelId){
        var local=inspection.local();
        if(!slot.tryAcquire())return local;
        try{
            var active=client.enabled(modelId);
            if(active.isEmpty())return local;
            String payload=json.writeValueAsString(inspection.summary());
            if(payload.length()>19000)return local;
            var messages=List.of(Map.of("role","system","content",DIAGNOSTIC_GUIDE),Map.of("role","user","content",payload));
            String content=client.chat(active.get(),messages,false);
            if(content.length()>24000)return local;
            var raw=json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(content);
            if(raw==null||!raw.isObject()||!local.status().equals(raw.path("status").asText())
                    ||!raw.path("issues").isArray()||raw.path("issues").size()!=local.issues().size())return local;
            String summary=diagnosticText(raw,"summary");
            var issues=new ArrayList<Issue>();
            for(var item:raw.get("issues")){
                var original=local.issues().get(issues.size());
                if(!original.severity().equals(diagnosticText(item,"severity")))return local;
                diagnosticText(item,"title");
                diagnosticText(item,"location");
                diagnosticText(item,"detail");
                // Keep exact local evidence and fixes even if the model only offers general advice.
                String suggestion=diagnosticText(item,"suggestion");
                issues.add(new Issue(original.severity(),original.title(),original.location(),original.detail(),
                        original.suggestion().equals(suggestion)?suggestion:original.suggestion()+" "+suggestion));
            }
            return new Report(local.status(),summary,issues,true,active.get().modelName(),"",local.fixes());
        }catch(InterruptedException ex){
            Thread.currentThread().interrupt();
            return local;
        }catch(IOException|RuntimeException ex){
            return local;
        }finally{slot.release();}
    }
    private static String diagnosticText(JsonNode node,String key)throws IOException{
        var field=node.path(key);
        if(!field.isTextual()||field.asText().isBlank()||field.asText().length()>1000)throw new IOException();
        return field.asText().strip();
    }
    private String event(String type,Map<String,?> fields) throws IOException {
        var event=new LinkedHashMap<String,Object>(fields);
        event.put("type",type);
        return "data: "+json.writeValueAsString(event)+"\n\n";
    }
    private List<Map<String,String>> prompt(JsonNode request)throws IOException {
        if(request.path("state").hasNonNull("repair")){
            return List.of(Map.of("role","system","content",GUIDE),
                    Map.of("role","user","content",RepairPrompt.build(request.path("state"))));
        }
        var messages=request.path("messages");
        if(!messages.isArray() || messages.isEmpty())throw new IOException();
        var recent=new ArrayList<Map<String,String>>();
        recent.add(Map.of("role","system","content",GUIDE));
        int remaining=10000;
        for(int i=messages.size()-2;i>=Math.max(0,messages.size()-17);i--){
            var m=messages.get(i);
            String role=m.path("role").asText(),text=m.path("content").asText("");
            if(!("user".equals(role)||"assistant".equals(role))||text.isBlank())continue;
            if(text.length()>remaining)break;
            remaining-=text.length();
            recent.add(1,Map.of("role",role,"content",text));
        }
        String question=messages.get(messages.size()-1).path("content").asText("");
        var state=request.path("state");
        var contextNode=json.createObjectNode();
        for(String key:List.of("plan","fields","layout"))contextNode.set(key,state.path(key));
        String context=json.writeValueAsString(contextNode);
        if(context.length()>26000 || question.length()>2500 || question.isBlank())throw new IOException();
        var prompt=new StringBuilder("当前方案和表头：").append(context);
        var confirmed=strings(state.path("confirmed"),20,240);
        if(!confirmed.isEmpty())prompt.append("\n已确认口径：\n- ").append(String.join("\n- ",confirmed));
        prompt.append("\n本次要求：").append(question);
        if(state.path("forcePropose").asBoolean(false)){
            prompt.append("\n指令：用户要求立即按已确认口径和合理默认规则生成完整可执行方案，不要继续追问，必须返回 mode=\"propose\" 及完整配置。");
            if(matchesMasterExample(state))prompt.append(MASTER_EXAMPLE);
        }
        recent.add(Map.of("role","user","content",prompt.toString()));
        return recent;
    }
    // Keep the forced-generation example out of unrelated workbooks and existing configurations.
    private static boolean matchesMasterExample(JsonNode state){
        var layout=state.path("layout");
        var plan=state.path("plan");
        var fields=state.path("fields");
        return plan.path("steps").isEmpty()&&plan.path("bindings").isEmpty()&&!plan.hasNonNull("split")
                &&plan.path("instructions").asText("").isBlank()&&fields.size()==2&&layout.size()==3
                &&"询证函".equals(layout.at("/0/sheet").asText())&&"设备报表".equals(layout.at("/1/sheet").asText())
                &&"往来明细".equals(layout.at("/2/sheet").asText())&&"合同号".equals(layout.at("/1/labels/A7").asText())
                &&"记账日期".equals(layout.at("/2/labels/A7").asText())
                &&hasFields(fields.path("导入底稿"),"SAP代码","客户名称","合同号","合同金额","收款合计","车间发货日期","应收账款余额","已开票金额")
                &&hasFields(fields.path("FBL5N客户明细账"),"客户","凭证日期","文本","总帐金额");
    }
    private static boolean hasFields(JsonNode columns,String... required){
        var names=new HashSet<String>();
        columns.forEach(column->names.add(column.asText()));
        return names.containsAll(List.of(required));
    }
    private static String clipped(JsonNode node,int limit){
        String value=node.isTextual()?node.asText().strip():"";
        return value.length()<=limit?value:value.substring(0,limit);
    }
    private static List<String> strings(JsonNode list,int count,int limit)throws IOException{
        if(list.isMissingNode()||list.isNull())return List.of();
        if(!list.isArray())throw new IOException();
        var values=new ArrayList<String>();
        for(var item:list){
            String value=clipped(item,limit);
            if(!value.isBlank())values.add(value);
            if(values.size()==count)break;
        }
        return values;
    }
    private ArrayNode questions(JsonNode items)throws IOException{
        var questions=json.createArrayNode();
        if(items.isMissingNode()||items.isNull())return questions;
        if(!items.isArray())throw new IOException();
        var ids=new HashSet<String>();
        for(var item:items){
            if(questions.size()==6)break;
            String label=clipped(item.path("question"),240);
            if(label.isBlank())throw new IOException();
            String id=clipped(item.path("id"),32);
            int index=questions.size()+1;
            while(id.isBlank()||ids.contains(id))id="q"+index++;
            ids.add(id);
            var q=questions.addObject().put("id",id).put("question",label);
            q.set("options",json.valueToTree(strings(item.path("options"),6,100)));
            q.put("multi",item.path("multi").isBoolean()&&item.path("multi").asBoolean());
        }
        return questions;
    }
    JsonNode validate(String content) throws IOException {
        if(content.length()>24000)throw new IOException();
        var raw=json.readTree(content);
        if(raw==null || !raw.isObject() || !raw.path("message").isTextual() || raw.path("message").asText().isBlank())throw new IOException();
        var result=json.createObjectNode().put("message",raw.get("message").asText());
        result.set("understood",json.valueToTree(strings(raw.path("understood"),20,240)));
        var types=Map.of("sources",FlowEngine.Source.class,"steps",FlowEngine.Step.class,"outputs",FlowEngine.Output.class,"bindings",FlowLayout.Binding.class);
        boolean clarify="clarify".equals(raw.path("mode").asText());
        boolean hasPatch=raw.hasNonNull("split")||types.keySet().stream().anyMatch(k->raw.path(k).isArray()&&!raw.path(k).isEmpty());
        if(clarify||!hasPatch){
            result.put("mode","clarify");
            result.set("questions",questions(raw.path("questions")));
            for(String key:types.keySet()){
                if(!clarify&&raw.has(key)&&!raw.get(key).isArray())throw new IOException();
                result.putArray(key);
            }
            return result;
        }
        result.put("mode","propose").putArray("questions");
        if(raw.hasNonNull("split")){
            var split=json.treeToValue(raw.get("split"),FlowBatch.Split.class);
            if(split.input()==null||split.input().isBlank()||split.field()==null||split.field().isBlank()
                    ||split.keys()!=null&&(split.keys().size()>56||split.keys().containsValue(null)))throw new IOException();
            result.set("split",json.valueToTree(split));
        }
        for(var entry:types.entrySet()){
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
    @FunctionalInterface interface Sink {void write(String event)throws IOException;}
    String run(JsonNode request)throws IOException {
        var events=new StringBuilder();
        stream(request,events::append);
        return events.toString();
    }
    private void progress(Sink sink,String phase,int attempt)throws IOException{
        sink.write(event("STATE_SNAPSHOT",Map.of("snapshot",Map.of("progress",Map.of("phase",phase,"attempt",attempt)))));
    }
    private JsonNode propose(JsonNode request,Sink sink,int attempt)throws IOException,InterruptedException,ExecutionException{
        var state=request.path("state");
        var messages=prompt(request);
        var active=client.active(state.path("modelId").asLong(-1),model);
        progress(sink,"模型思考中",attempt);
        // Only the request thread writes SSE. A failed flush cancels the in-flight HTTP request.
        var task=new FutureTask<>(()->client.chat(active,messages,false));
        var worker=new Thread(task,"flow-assistant-chat");
        worker.setDaemon(true);
        worker.start();
        String content;
        try{
            while(true){
                try{content=task.get(4,TimeUnit.SECONDS);break;}
                catch(TimeoutException pending){sink.write(": heartbeat\n\n");}
            }
        }finally{task.cancel(true);}
        progress(sink,"校验方案结构",attempt);
        if(!state.hasNonNull("repair"))return validate(content);
        if(content.length()>24000||!(json.readTree(content) instanceof ObjectNode raw))throw new IOException();
        // Repair steps and mappings against the original source configuration. A model must
        // never select a different row as a header and send its cell values back on a retry.
        raw.putArray("sources");
        var result=(ObjectNode)validate(raw.put("mode","propose").toString());
        if(!"propose".equals(result.path("mode").asText()))throw new IOException();
        var confirmed=strings(state.path("confirmed"),20,240);
        if(!confirmed.isEmpty())result.set("understood",json.valueToTree(confirmed));
        return result;
    }
    void stream(JsonNode request,Sink sink)throws IOException {
        String run=request.path("runId").asText(),thread=request.path("threadId").asText(),id=UUID.randomUUID().toString();
        Map<String,String> ids=Map.of("runId",run,"threadId",thread);
        int attempt=request.at("/state/repair/attempt").asInt(0);
        sink.write(event("RUN_STARTED",ids));
        progress(sink,"分析表头与版式",attempt);
        JsonNode result;
        if(!slot.tryAcquire())result=json.createObjectNode().put("message","模型正在处理另一条请求，请稍后重试。");
        else try {
            result=propose(request,chunk->{
                try{sink.write(chunk);}
                catch(IOException disconnected){throw new java.io.UncheckedIOException(disconnected);}
            },attempt);
        } catch (java.io.UncheckedIOException disconnected){
            throw disconnected.getCause();
        } catch (InterruptedException ex){
            Thread.currentThread().interrupt();throw new IOException(ex);
        } catch (IOException | ExecutionException | IllegalArgumentException ex) {
            result=json.createObjectNode().put("message","未能取得有效建议。请测试模型连接或简化要求后重试。草稿未修改。");
        } finally {slot.release();}
        sink.write(event("TEXT_MESSAGE_START",Map.of("messageId",id,"role","assistant"))
                +event("TEXT_MESSAGE_CONTENT",Map.of("messageId",id,"delta",result.path("message").asText()))
                +event("TEXT_MESSAGE_END",Map.of("messageId",id))
                +event("STATE_SNAPSHOT",Map.of("snapshot",Map.of("proposal",result)))
                +event("RUN_FINISHED",ids));
    }
}
