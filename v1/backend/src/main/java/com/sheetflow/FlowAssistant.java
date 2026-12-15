package com.sheetflow;

import com.sheetflow.excel.FlowEngine;
import com.sheetflow.excel.FlowDataInspector.*;
import com.sheetflow.excel.FlowBatch;
import com.sheetflow.excel.FlowLayout;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** AG-UI agent. Its only write capability is returning a proposed, typed patch to the browser. */
@Component
class FlowAssistant {
    private static final Logger log=LoggerFactory.getLogger(FlowAssistant.class);
    private static final String GUIDE="""
        你是通用 Excel 模板设计助手。用中文回答，只返回一个 JSON 对象，格式为
        {"mode":"clarify或propose","message":"简短说明，标明建议，不能声称已执行或保存","understood":[],"questions":[],"sources":[],"steps":[],"outputs":[],"bindings":[]}。
        先分析 fields 真实列名、layout 模板标签和已有方案。每轮都在 understood 中完整保留已确认口径，合并本轮新确认的内容，以最新纠正为准。不要恢复用户从已确认口径移除的假设。最多20条，每条不超过240字，不把待选项当成已确认事实。
        先问再做：需求笼统或存在影响结果的关键歧义时，除非用户要求立即生成，必须返回 "mode":"clarify"，不要盲猜。用业务人员听得懂的大白话提问，不要在问题里使用 join、manyToOne、split.keys、rows 等技术术语。重点检查：主表同时有单号/函号列（如询证函编号）与客户编码时，是按单号/函号独立出文件（一客多函分开出）还是按客户合并；明细/流水表是只保留主表在册合同流水（剔除历史与非底稿合同）还是保留该客户全部流水；同合同多行记录是求和还是取最大值；总账科目或凭证类型筛选；已发货/未发货判断依据；计算公式与模板中无法唯一匹配的单元格。
        例如只说“用两份表按模板出询证函”，即使知道要分文件，也要先核实分函单位（按函号还是按客户）、同合同汇总规则、科目/凭证筛选和明细账是否仅保留底稿合同。只问尚未明确的问题，每轮选最关键的2至4个，结合实际列名给出2至3个简短可点选选项，推荐项在前，允许多选时 multi 为 true。
        questions 示例：[{"id":"q1","question":"同一客户有多个询证函编号时，如何拆分文件？","options":["按询证函编号独立出函（一客多函分开出）","按SAP代码合并为一封"],"multi":false},{"id":"q2","question":"往来明细（流水）需要包含哪些合同？","options":["只保留导入底稿中出现的合同（剔除历史/零星合同）","保留该客户全部往来流水"],"multi":false}]。澄清时 sources、steps、outputs、bindings 均为空数组，省略 split。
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
        表头下一行才是明细行。layout 中的 detailTargets 是已定位好的明细空行目标坐标（用于 rows），valueTargets 是已定位好的单值空位目标坐标（用于 first/sum/count）；标注时优先直接采用 detailTargets 和 valueTargets 中的坐标，严禁把 labels 里的表头格或 formulas 里的公式格作为目标！同一单元格严禁重复标注，outputs 的 sheet 名称不得重复。模板中已有的固定文字（如发函单位、地址、联系人、电话、邮编、标题等）不可由你标注覆盖；若用户要求修改这类固定抬头，请在 message 中提示用户在 Excel 模板里改好后上传或手动点击单元格标注，其余动态步骤与标注正常返回。
        单个值不得放在明细行。需要按条件分别汇总填到不同单值格时（例如已发货与未发货分别填到两个金额空位），必须先用两个 filter 步拆成两张表，再分别用 sum 绑定到 valueTargets 对应的两个格（绝不绑定到 formulas 里的小计/合计公式格）。没有明确拆分依据时不要将一个金额字段填到借贷两列，不要把多位客户的数据当作一位客户的结果。
        优先逐列匹配同名表头，不要漏列或用编号替代名称。formulas 是原有公式的位置，已有合计公式时不再增加合计。
        保留已有步骤。若缺字段且用户给出加工要求，先定义加工步骤再绑定计算结果；无法确定的字段跳过并说明。没有 layout 不得给出标注。
        涉及改变结果时要同步更新相关输出 input，否则新步骤不会反映到导出。保留没有要求删除的输出。
        逐字复制 fields 列名，尤其要区分“账”和“帐”。筛选时不等于一个固定值用 ne，多个候选值才用 notIn。严禁凭空编造未出现在 fieldEnums 或对话中的筛选常量（如总账科目号、凭证类型等）！fieldEnums 是原表脱敏后的真实低基数代码值：构造 eq/ne/in/notIn 筛选时只能使用 fieldEnums 中真实存在的值或用户明确给出的值；若某代码列在 fieldEnums 里只有 1 个值或用户未指定编码，不要画蛇添足捏造编码筛选，必要时在澄清题里直接列出 fieldEnums 真实值供点选。
        大白话意图翻译（用户无需使用技术术语，由你自动翻译为正确步骤，严格套用以下结构并将列名替换为实际 fields 列名）：
        - 主表去表尾合计与按合同合并：第一步必须先 {"name":"有效底稿","op":"filter","input":"<主表>","field":"合同号","fn":"notEmpty","constant":true,"arg":""} 排除空行/合计行，切勿直接对未筛选的原表做 group；再 group 按 ["询证函编号","SAP代码","客户名称","合同号"] 分组（keys 必须包含合同号！金额/收款/余额 sum，已开票 max，发货日期 first）；算未开票金额用 calc(sub)：合同金额 减 已开票金额（记住该计算步骤名，后续设备报表/合同明细的 rows 标注和 split.input 必须引用这个计算步骤名，不要引用上游未含“未开票金额”的汇总步骤）；已发货/未发货分别用 filter(车间发货日期 notEmpty / empty)，并在首表金额空位（贵公司欠本公司）对这两张表的 应收账款余额 分别做 sum；合同明细表直接用该合同计算步骤做 rows 逐行展开，不要再二次汇总合并合同。
        - 模式一（按客户合并且保留全客户流水）：两张表保持独立数据流，禁止只按客户做多对多 join；直接用 split.keys 将明细表客户列映射到主表客户编码，且不得漏掉用于合计的上游表（如 "keys":{"逐合同计算余额":"客户","剔除重分类":"客户"}）。
        - 模式二（按函号/单号独立出函，或明细只保留主表在册合同，如用户说“一函一文件”“同一客户不同编号分开出”“只留底稿里的合同”“去掉历史/配件杂项”）：
          1) 主表已按合同汇总保证右表 (客户编码, 合同号) 唯一；
          2) 明细表筛选科目与凭证类型后，以明细表为左表、合同汇总为右表做 manyToOne 双键关联：{"name":"匹配底稿合同","op":"join","input":"<筛后明细>","right":"<合同汇总>","fn":"manyToOne","keys":["客户","付款参考"],"match":["SAP代码","合同号"]}；
          3) 用 {"name":"底稿合同流水","op":"filter","input":"匹配底稿合同","field":"询证函编号","fn":"notEmpty","constant":true,"arg":""} 剔除非底稿合同；
          4) 对“底稿合同流水”按凭证日期升序 sort，再做 {"name":"逐合同计算余额","op":"ledger","input":"<已排序>","keys":["询证函编号","付款参考"],"field":"总帐金额","arg":"文本"}（arg 不可省略，金额列用总帐金额）；
          5) 明细表逐行展开用“逐合同计算余额”的 凭证日期、文本、借方、贷方、滚动余额，合计单值（如 E9）对“底稿合同流水”的 总帐金额 sum（切勿对过滤前的表求和）；
          6) split 按函号列拆分：{"input":"<合同计算结果>","field":"询证函编号","pattern":"{分组}_{客户名称}_询证函","keys":{}}（各表均已有“询证函编号”列，keys 留空）。
        必查项：split.input 与首表抬头（如客户名称、编号的 first）必须引用包含全部记录的合同计算表（严禁引用“已发货/未发货”子集）；manyToOne 的 right 必须是已 group 汇总的合同表（严禁引用未汇总的有效底稿）；若首表有已发货、未发货两个金额空位，steps 必须包含对应的两个 filter（日期 notEmpty / empty），两格分别对其 应收账款余额 sum（严禁对 ledger 步骤做 sum）；若明细表有合计空位（如 E9），对 ledger 之前已完成过滤的流水表金额列 sum。
        横向补列同样用 join，例如 {"name":"补列","op":"join","input":"订单汇总","right":"回款汇总","keys":["客户编号"],"match":["客户编码"]}。match 必须是数组。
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
            你是 Excel 数据体检助手。仅依据匿名结构统计，用简洁自然的中文给出判断。不得猜测名称、编码、金额或业务场景。
            summary 只写一至两句，概括文件数和原始总行数（直接使用 sourceRows，禁止自行推算）、分组匹配数、
            勾稽一致数和主要根因。groups 为 0 时省略分组情况，reconciledGroups 为 null 时不要声称已核对金额。
            分组核对时 summary 使用以下句式，变量替换为实际统计数，省略无数据的部分：
            “共 X 份文件、sourceRows 行，groups 组中 matchedGroups 组完整匹配，reconciledGroups 组金额勾稽一致。未匹配原因包括筛选排除 filteredOut 组、编码格式差异 formatMismatch 组、原表缺失 absentInSource 组。”
            第二句只列出非零根因，不要用问题标题代替根因。
            各问题可能涉及同一分组，不能累加推断受影响总数。按各项 type 和非零计数给出不同的具体操作，避免重复套话：
            filteredOut 核查筛选条件、凭证类型或科目范围；formatMismatch 确认编码含义后使用一键对齐前导零与空格；
            absentInSource 核对 ERP 导出范围或零余额分组；跨表金额勾稽存在差异时按差额从大到小复核两侧合计和筛选范围。
            不得建议删除空分组定义。保留 status 和 findings 的顺序、数量、严重程度。位置用序号或“分组核对”。只返回中文 JSON：
            {"status":"PASS|WARN|ERROR","summary":"体检结论","issues":[{"severity":"error|warn|info","title":"问题类型","location":"位置","detail":"原因","suggestion":"具体修复步骤"}]}
            """;
    // Keep the quantitative sentence authoritative even if a model counts only the first upload.
    private static String diagnosticSummary(Summary stats,String response){
        if(stats.groups()==0)return response;
        String headline="共 "+stats.files().size()+" 份文件、"+stats.sourceRows()+" 行，"+stats.groups()+
                " 组中 "+stats.matchedGroups()+" 组完整匹配"+
                (stats.reconciledGroups()==null?"":"，"+stats.reconciledGroups()+" 组金额勾稽一致")+"。";
        var sentences=response.split("。",3);
        if(sentences.length<2||sentences[1].isBlank())return headline;
        String insight=sentences[1].strip();
        if(insight.contains("删除空分组")||insight.contains("份文件")||insight.contains("勾稽一致"))return headline;
        return headline+insight+"。";
    }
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
            String summary=diagnosticSummary(inspection.summary(),diagnosticText(raw,"summary"));
            var issues=new ArrayList<Issue>();
            var advice=new HashSet<String>();
            for(var item:raw.get("issues")){
                var original=local.issues().get(issues.size());
                if(!original.severity().equals(diagnosticText(item,"severity")))return local;
                diagnosticText(item,"title");
                diagnosticText(item,"location");
                diagnosticText(item,"detail");
                String suggestion=diagnosticText(item,"suggestion");
                if(!advice.add(suggestion)||suggestion.matches("(?s).*删除.{0,10}空分组.*"))suggestion=original.suggestion();
                // Retain precise local column/header instructions. Group evidence already supplies the specifics.
                else if(original.items().isEmpty()&&!suggestion.contains(original.suggestion()))
                    suggestion=original.suggestion()+" "+suggestion;
                issues.add(new Issue(original.severity(),original.title(),original.location(),original.detail(),suggestion,original.items(),original.action()));
            }
            return new Report(local.status(),summary,issues,true,active.get().modelName(),"",local.fixes(),local.overview());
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
        var enums=sanitizeEnums(state.path("fieldEnums"));
        if(!enums.isEmpty())contextNode.set("fieldEnums",enums);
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
    static ObjectNode sanitizeEnums(JsonNode node){
        var out=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        if(node==null||!node.isObject())return out;
        node.fields().forEachRemaining(src->{
            if(out.size()>=16||!src.getValue().isObject())return;
            String sname=src.getKey().strip();
            if(sname.isEmpty()||sname.length()>80||sname.matches(".*(@|[0-9]{7,}|公司|电话[:：]).*"))return;
            var cols=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
            src.getValue().fields().forEachRemaining(col->{
                if(cols.size()>=8||!col.getValue().isArray())return;
                String cname=col.getKey().strip();
                if(cname.isEmpty()||cname.length()>80||cname.matches(".*(@|[0-9]{7,}|公司|电话[:：]).*"))return;
                var vals=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
                for(var v:col.getValue()){
                    String text=v.isTextual()?v.asText().strip():"";
                    if(text.matches("[A-Za-z0-9_/-]{1,16}")&&vals.size()<12)vals.add(text);
                }
                if(!vals.isEmpty())cols.set(cname,vals);
            });
            if(!cols.isEmpty())out.set(sname,cols);
        });
        return out;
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
        if(content.length()>24000)throw new IOException("response_too_long");
        var raw=json.readTree(content);
        if(raw==null || !raw.isObject() || !raw.path("message").isTextual() || raw.path("message").asText().isBlank())throw new IOException("missing_message");
        var result=json.createObjectNode().put("message",raw.get("message").asText());
        result.set("understood",json.valueToTree(strings(raw.path("understood"),20,240)));
        var types=Map.of("sources",FlowEngine.Source.class,"steps",FlowEngine.Step.class,"outputs",FlowEngine.Output.class,"bindings",FlowLayout.Binding.class);
        boolean clarify="clarify".equals(raw.path("mode").asText());
        boolean hasSplit=raw.hasNonNull("split")&&!(raw.get("split").isObject()&&raw.get("split").isEmpty());
        boolean hasPatch=hasSplit||types.keySet().stream().anyMatch(k->raw.path(k).isArray()&&!raw.path(k).isEmpty());
        if(clarify||!hasPatch){
            result.put("mode","clarify");
            result.set("questions",questions(raw.path("questions")));
            for(String key:types.keySet()){
                if(!clarify&&raw.hasNonNull(key)&&!raw.get(key).isArray())throw new IOException("invalid_section:"+key);
                result.putArray(key);
            }
            return result;
        }
        result.put("mode","propose").putArray("questions");
        if(hasSplit){
            var split=json.treeToValue(raw.get("split"),FlowBatch.Split.class);
            if(split.input()==null||split.input().isBlank()||split.field()==null||split.field().isBlank()
                    ||split.keys()!=null&&(split.keys().size()>56||split.keys().containsValue(null)))throw new IOException("invalid_split");
            result.set("split",json.valueToTree(split));
        }
        for(var entry:types.entrySet()){
            var list=raw.get(entry.getKey());
            var arr=result.putArray(entry.getKey());
            if(list==null||list.isNull())continue;
            if(!list.isArray() || list.size()>40)throw new IOException("invalid_section:"+entry.getKey());
            for(var item:list){
                if(!item.isObject() || item.path(Set.of("outputs","bindings").contains(entry.getKey())?"sheet":"name").asText("").isBlank())
                    throw new IOException("missing_item_key:"+entry.getKey());
                var obj=(ObjectNode)item.deepCopy();
                if("steps".equals(entry.getKey())&&obj.has("arg")&&obj.get("arg").isArray()
                        &&Set.of("in","notIn").contains(obj.path("fn").asText())){
                    var joined=new ArrayList<String>();
                    for(var v:obj.get("arg"))if(v.isValueNode()&&!v.isNull())joined.add(v.asText());
                    obj.put("arg",String.join(",",joined));
                }
                if("bindings".equals(entry.getKey())&&obj.path("cell").isTextual()){
                    String cleaned=obj.get("cell").asText().strip().replace("$","").toUpperCase(Locale.ROOT);
                    obj.put("cell",cleaned);
                }
                for(String k:List.of("columns","metrics","match","keys")){
                    if(!obj.hasNonNull(k))continue;
                    if(!obj.get(k).isArray() || obj.get(k).size()>64)throw new IOException("invalid_array:"+entry.getKey()+"."+k);
                    for(var value:obj.get(k)){
                        if(k.equals("columns")||k.equals("metrics")){
                            if(!value.isObject())throw new IOException("invalid_object_entry:"+entry.getKey()+"."+k);
                        } else if(!value.isTextual())throw new IOException("invalid_text_entry:"+entry.getKey()+"."+k);
                    }
                }
                if(obj.has("op")&&!"steps".equals(entry.getKey()))throw new IOException("unexpected_op:"+entry.getKey());
                var parsed=json.treeToValue(obj,entry.getValue());
                if(parsed instanceof FlowLayout.Binding b && (b.cell()==null || !b.cell().matches("[A-Z]{1,2}[1-9][0-9]{0,2}")
                        || b.field()==null || b.input()==null || b.mode()==null || !Set.of("first","sum","count","rows").contains(b.mode())))
                    throw new IOException("invalid_binding");
                if(entry.getKey().equals("steps") && !Set.of("append","select","filter","group","join","if","calc","sort","dedup","ledger","subtotal","formula")
                        .contains(obj.path("op").asText()))throw new IOException("invalid_op");
                if(parsed instanceof FlowEngine.Step step){
                    if(Set.of("filter","if").contains(step.op())&&!FlowEngine.COMPARISONS.contains(obj.path("fn").asText()))
                        throw new IOException("invalid_comparison_fn");
                    if("group".equals(step.op())&&(step.metrics()==null||step.metrics().isEmpty()||
                            step.metrics().stream().anyMatch(c->c.fn()==null||!FlowEngine.AGGREGATIONS.contains(c.fn()))))
                        throw new IOException("invalid_group_metric");
                }
                arr.add(obj);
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
            Throwable root=ex instanceof ExecutionException && ex.getCause()!=null ? ex.getCause() : ex;
            String code=failureCode(root);
            log.warn("FlowAssistant failed: {}",code);
            result=json.createObjectNode().put("message",failureMessage(code));
        } finally {slot.release();}
        sink.write(event("TEXT_MESSAGE_START",Map.of("messageId",id,"role","assistant"))
                +event("TEXT_MESSAGE_CONTENT",Map.of("messageId",id,"delta",result.path("message").asText()))
                +event("TEXT_MESSAGE_END",Map.of("messageId",id))
                +event("STATE_SNAPSHOT",Map.of("snapshot",Map.of("proposal",result)))
                +event("RUN_FINISHED",ids));
    }
    private static String failureCode(Throwable root){
        if(root instanceof java.net.http.HttpTimeoutException)return "timeout";
        if(root instanceof java.net.ConnectException)return "connect";
        if(root instanceof UnrecognizedPropertyException up){
            String prop=Objects.toString(up.getPropertyName(),"");
            return prop.matches("[A-Za-z0-9_]{1,40}")?"unknown_field:"+prop:"unknown_field";
        }
        if(root instanceof com.fasterxml.jackson.core.JsonProcessingException)return "invalid_json";
        String msg=Objects.toString(root.getMessage(),"");
        if(msg.matches("HTTP [0-9]{3}"))return msg;
        if(msg.matches("[a-z0-9_:.]{3,60}"))return msg;
        return root.getClass().getSimpleName();
    }
    private static String failureMessage(String code){
        if("timeout".equals(code))return "模型响应超时，请稍后重试或简化要求。草稿未修改。";
        if("connect".equals(code))return "无法连接到所选模型服务，请检查网络或模型设置。草稿未修改。";
        if(code.startsWith("HTTP "))return "模型接口返回 "+code+"，请检查模型名称、API Key 或额度后重试。草稿未修改。";
        if("truncated".equals(code)||"response_too_long".equals(code))return "模型返回内容过长被截断，请分步提问或简化要求后重试。草稿未修改。";
        if("invalid_json".equals(code)||"empty_content".equals(code))return "模型未返回有效 JSON 格式，请重试或切换更稳定的模型。草稿未修改。";
        if(code.startsWith("unknown_field:"))return "模型返回了不支持的字段（"+code.substring(14)+"），请重试或切换模型。草稿未修改。";
        if(code.startsWith("invalid_")||code.startsWith("missing_")||code.startsWith("unexpected_"))
            return "模型返回方案结构不合规（"+code+"），请重试或简化要求。草稿未修改。";
        return "未能取得有效建议。请测试模型连接或简化要求后重试。草稿未修改。";
    }
}
