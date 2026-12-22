package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sheetflow.excel.FlowEngine;
import com.sheetflow.excel.FlowEngine.Plan;
import com.sheetflow.excel.TabularReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static java.util.Map.entry;

final class McpProtocol {
    static final int MAX_PLAN=32000;
    static final List<String> MODES=List.of("rows","first","sum","count","serial");
    static final Map<String,String> OPS=Map.ofEntries(
        entry("select","metrics 按顺序选列和改名，field 为列名，as 为新列名"),
        entry("filter","比较 field 与 arg，fn 取 comparisons。constant=true 时 arg 是固定值，否则为列名。empty/notEmpty 无需 arg，in/notIn 用逗号分隔"),
        entry("if","条件同 filter，yes/no 为结果文本，as 为新列名"),
        entry("classify","if 的别名，保存为 if"),
        entry("calc","field 与 arg 运算，constant=true 表示 arg 为固定值，fn 取 calculations，as 为新列名"),
        entry("formula","arg 为行公式，用 [列名] 引用当前行，as 为新列名，例如 [金额]*0.13"),
        entry("sort","按 field 排序，fn 为 asc/desc/numAsc/numDesc"),
        entry("dedup","keys 指定去重列，fn 为 first/last"),
        entry("ffill","keys 指定 1–64 个向下填充列，可用 field 指定变化时重置的锚点列"),
        entry("pivot","keys 为 1–8 个分组列，field 为转列字段，arg 为值列，fn 取 aggregations，可用 as 指定列名前缀"),
        entry("unpivot","keys 为保留列，match 为展开列，field/as 指定项目列和数值列的新名称，fn=all 保留空值"),
        entry("group","keys 为分组列，[] 表示整体汇总。metrics 每项填写 field、as 和 fn，fn 取 aggregations，count 可省略 field"),
        entry("join","左关联 right，keys 与 match 分别为对应的左右键。fn 为 oneToOne/oneToMany/manyToOne/manyToMany"),
        entry("append","纵向追加列名相同的 right"),
        entry("subtotal","keys 为 1–8 层分组列，match 为求和列，field 为小计标签所在列"),
        entry("reconcile","right 为底稿。keys 依次为流水的客户、合同、科目、凭证类型、凭证编号、凭证日期、反记账，match 依次为底稿的客户、合同、分组。field 为金额列，arg 为摘要列，as 为新分组列，fn 为 matched/fallback"),
        entry("ledger","keys 分组，arg 为摘要列，field 为带符号金额；fn=columns 时 field 为借方列、match=[贷方列]，保留红冲，空白按零计算。as 指定小计后缀。按输入顺序生成借方、贷方、滚动余额和小计"));
    private static final Map<String,String> TEXT=Map.of("type","string");
    private static Map<String,Object> array(Object items,int min,int max){
        return Map.of("type","array","items",items,"minItems",min,"maxItems",max);
    }
    private static Map<String,Object> object(Map<String,?> properties,String... required){
        return Map.of("type","object","properties",properties,"required",required,"additionalProperties",false);
    }
    static Map<String,Object> schema(){
        var source=object(Map.of("name",TEXT,"sheet",TEXT,"header",Map.of("type","integer","minimum",1,"maximum",100)),"name","header");
        var column=object(Map.of("field",TEXT,"as",TEXT,"fn",TEXT));
        var strings=Map.of("type","array","items",TEXT);
        var columns=Map.of("type","array","items",column);
        var step=object(Map.ofEntries(entry("name",TEXT),entry("op",Map.of("type","string","enum",OPS.keySet())),
                entry("input",TEXT),entry("right",TEXT),entry("keys",strings),entry("match",strings),entry("metrics",columns),
                entry("field",TEXT),entry("fn",TEXT),entry("arg",TEXT),entry("constant",Map.of("type","boolean")),
                entry("as",TEXT),entry("yes",TEXT),entry("no",TEXT)),"name","op","input");
        var output=object(Map.of("sheet",TEXT,"input",TEXT,"columns",columns),"sheet","input");
        var binding=object(Map.of("sheet",TEXT,"cell",Map.of("type","string","description","原版式坐标，例如 B3，前 100 行、64 列"),
                "input",TEXT,"field",TEXT,"mode",Map.of("enum",MODES),
                "endRow",Map.of("type","integer","minimum",1,"description","rows 可选，整行替换至原模板第几行（含），同一行标一次即可"),
                "subtotalRow",Map.of("type","integer","minimum",1,"description","替换区内的小计样式行，须与 endRow 同时提供"),
                "replaceFormula",Map.of("type","boolean","description","仅在确认覆盖时为 true，使用绑定值替代该格公式")),"sheet","cell","mode");
        var split=object(Map.of("input",TEXT,"field",TEXT,"keys",Map.of("type","object","additionalProperties",TEXT),
                "pattern",Map.of("type","string","description","如 {序号}_{分组}_{客户}，可用 {流水号}"),
                "serialRule",TEXT),"input","field");
        var plan=object(Map.of("sources",array(source,1,16),"steps",array(step,0,40),"outputs",array(output,0,8),
                "instructions",TEXT,"bindings",array(binding,0,500),"split",Map.of("anyOf",List.of(split,Map.of("type","null"))),
                "serialRule",TEXT),"sources","steps","outputs");
        var response=new LinkedHashMap<String,Object>();
        response.put("limits",Map.of("maxSources",16,"maxSteps",40,"maxOutputs",8,"maxFiles",TabularReader.MAX_FILES,
                "maxBatchBytes",TabularReader.MAX_BATCH_BYTES,"maxLayoutBytes",5*1024*1024,"maxPlanBytes",MAX_PLAN));
        response.put("formula",Map.of(
                "functions",FlowEngine.formulaFunctions(),"maxChars",2048,
                "syntax","必须引用本行 [列名]，不要使用单元格地址、跨表引用或区域。函数清单表示允许调用，参数仍需满足函数要求。",
                "dates","源日期通常为 yyyy-MM-dd 文本。写入日期样式格用 DATEVALUE([日期]) 转为数值，空白先判断。已有序列值不要二次转换。",
                "examples",List.of("IF([日期]=\"\",\"\",DATEVALUE([日期]))","ROUND([税额]*1.13/0.13,0)",
                        "SUBSTITUTE([摘要],\"（只确认税金应收）\",\"\")","TEXT([编号],\"00\")","RIGHT(\"00\"&[编号],2)")));
        response.put("dryRun",Map.of("preview",List.of("none","selectedSheet","full"),"rowLimit","工作簿每页 1–100 行",
                "usage","优先 preview=none。选页需 sheet。validate=true 同时检查公式，referenceFile 或远程 compare=true 同时逐格比对。",
                "reuse","继续传 code 和 draftId 或文件。plan 可传 {baseRef:上次 planRef,patch:[{op:replace,path:/steps/0/arg,value:新值}]}。引用最多 10 分钟，过期重发完整方案。",
                "patch","最多 64 项，按顺序对 steps、bindings、outputs 数组、元素或元素字段 add/remove/replace，索引从 0 开始，追加用 /-。"));
        response.put("bindingNotes","sum 要指定 input 与 field，避开已经含小计的表。数值零和空白不同。subtotalRow 只提供小计样式，不能生成小计。");
        response.put("draftDeepLinkPattern","/#studio?code={code}&draft={draftId}");
        response.put("bindingModes",MODES);
        response.put("splitSchema",split);
        response.put("planSchema",plan);
        response.put("operators",OPS);
        response.put("comparisons",FlowEngine.COMPARISONS);
        response.put("calculations",FlowEngine.CALCULATIONS);
        response.put("aggregations",FlowEngine.AGGREGATIONS);
        response.put("naming",NAMING);
        response.put("usage","source0 对应 sources[0]，sheet 省略时读取首表，header 从 1 开始。input/right 引用源或之前的步骤名。运行至少需要一个输出，columns 为空时输出所有列。版式非 serial 标注需要 input 和 field。分组时使用 split.serialRule，keys 为表名到分组列的映射。");
        response.put("example",Map.of("sources",List.of(Map.of("name","订单","header",1)),"steps",List.of(),
                "outputs",List.of(Map.of("sheet","结果","input","订单","columns",List.of()))));
        return response;
    }

    private static final Set<String> PLAN_FIELDS=Set.of("sources","steps","outputs","instructions","bindings","split","serialRule");
    record Parsed(Plan plan,String text){}
    static Parsed parse(ObjectMapper mapper,String raw){
        check(raw.getBytes(StandardCharsets.UTF_8).length<=MAX_PLAN,"方案不能超过 32000 字节");
        try{
            JsonNode root=mapper.readTree(raw);
            check(root.isObject(),"请提供方案对象");
            root.fieldNames().forEachRemaining(k->check(PLAN_FIELDS.contains(k),"未知方案字段 "+k));
            for(var step:root.path("steps")){
                if("classify".equals(step.path("op").asText()))((ObjectNode)step).put("op","if");
            }
            var plan=mapper.treeToValue(root,Plan.class);
            check(plan.sources()!=null&&!plan.sources().isEmpty()&&plan.sources().size()<=16,"请指定 1–16 个数据源");
            check(plan.steps()!=null&&plan.steps().size()<=40&&plan.outputs()!=null&&plan.outputs().size()<=8,"最多 40 步、8 张输出表");
            for(var s:plan.sources())check(s!=null&&named(s.name())&&s.header()>=1&&s.header()<=100,"请核对源名称和表头行（1–100）");
            for(var step:plan.steps()){
                check(step!=null&&named(step.name())&&named(step.op())&&named(step.input()),"步骤缺少 name、op 或 input");
                check(noNulls(step.keys())&&noNulls(step.match())&&noNulls(step.metrics()),"步骤字段列表不能包含 null");
            }
            for(var out:plan.outputs()){
                check(out!=null&&named(out.sheet())&&named(out.input()),"输出缺少 sheet 或 input");
                check(noNulls(out.columns()),"输出列不能包含 null");
            }
            if(plan.bindings()!=null){
                check(plan.bindings().size()<=500,"最多 500 个标注");
                for(var b:plan.bindings())check(b!=null&&named(b.sheet())&&named(b.cell())&&b.mode()!=null&&MODES.contains(b.mode())
                        &&("serial".equals(b.mode())||named(b.input())&&named(b.field())),"请检查版式标注");
            }
            if(plan.split()!=null)check(named(plan.split().input())&&named(plan.split().field()),"请指定分组表和列");
            return new Parsed(plan,mapper.writeValueAsString(root));
        }catch(IOException e){throw new IllegalArgumentException("方案 JSON 格式、字段或类型无效");}
    }
    static final String NAMING="来源、步骤及新增计算列请用中文业务名，如客户明细账（FBL5N）、筛选收款凭证（ZR）、含税金额。避免步骤1、筛选2等占位名。按实际业务改名，更新所有表和列引用，重新试算至 namingIssues 为空再同步。";
    private static final Set<String> COMPUTED=Set.of("if","calc","formula","reconcile");
    static List<String> namingIssues(Plan plan){
        var issues=new ArrayList<String>();
        for(int i=0;i<plan.sources().size();i++)
            checkName(issues,"sources["+i+"].name",plan.sources().get(i).name());
        for(int i=0;i<plan.steps().size();i++){
            var step=plan.steps().get(i);
            String path="steps["+i+"]";
            checkName(issues,path+".name",step.name());
            if(COMPUTED.contains(step.op()))checkName(issues,path+".as",step.as());
            if("group".equals(step.op())&&step.metrics()!=null)
                for(int m=0;m<step.metrics().size();m++)
                    checkName(issues,path+".metrics["+m+"].as",step.metrics().get(m).as());
        }
        return issues;
    }
    private static void checkName(List<String> issues,String path,String value){
        if(value==null||value.isBlank())return; // optional aliases may preserve an existing heading
        String compact=value.replaceAll("[\\s\\p{Z}_-]","");
        if(compact.codePoints().noneMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN)
                ||compact.matches("(步骤|数据源|来源|筛选|过滤|计算|加工|汇总|分组|临时表|中间表|字段|列)[0-9０-９A-Za-z]*"))
            issues.add(path);
    }

    private static boolean noNulls(List<?> items){return items==null||items.stream().noneMatch(Objects::isNull);}
    private static boolean named(String value){return value!=null&&!value.isBlank()&&value.length()<=80;}
    static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
}
