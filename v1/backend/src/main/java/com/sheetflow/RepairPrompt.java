package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.FlowEngine;
import com.sheetflow.excel.FlowEngine.*;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/** Rebuild repair context from schema only. Never serialize a trial, free-form error or proposal verbatim. */
final class RepairPrompt {
    private RepairPrompt(){}
    private static final Set<String> OPS=Set.of("append","select","filter","group","join","if","calc","sort","dedup","ledger","reconcile","subtotal","formula","ffill","pivot","unpivot");
    private static final Pattern MISSING_REF=Pattern.compile("(?s)公式找不到列「(.+)」（第 ([0-9]{1,4}) 个列引用）");
    private static final Set<String> FUNCTIONS=Set.of("sum","max","min","count","avg","first","last","rows","serial",
            "eq","ne","in","notIn","contains","empty","notEmpty","gt","gte","lt","lte","oneToOne","oneToMany",
            "manyToOne","manyToMany","asc","desc","numAsc","numDesc","add","sub","mul","div","concat","coalesce","nonEmpty","all");
    static String safeName(String text){
        if(text==null||text.length()>160)return "";
        String clean=text.replaceAll("[\\p{Cc}\\p{Cf}]","").strip();
        return clean.length()<=80&&!clean.matches("(?i).*(@|[0-9]{7,}|公司|电话[:：]|[.](?:xlsx?|xlsm|csv)(?:$|[.])).*")?clean:"";
    }
    static final String NUMBER_GUIDE="数值错误的 steps 和 bindings 路径按合并后方案从 0 开始，failedStep、stage、column 从 1 开始。遇到 numberIssue 时先核对列、运算和用户已指定的筛选。blankRows 是空白行数，nonNumericRows 是非空的非数字行数，其中 cleanableRows 可清理。不得擅自删行、填零或改变合计口径。若列和规则正确，保留原规则，提示用户核对原表，有可清理值时建议开启数值格式清理。";
    // The engine identifies the actual operand. Never infer it from a filename, row or quoted value.
    static ObjectNode numberFailure(FlowEngine engine,Preview preview,int index){
        var failure=engine.failedNumber();
        var step=failure.step();
        String field=failure.field(),path="steps["+index+"]";
        var result=JsonNodeFactory.instance.objectNode().put("failedStep",index+1);
        if(field==null)return result.put("errorCode","INVALID_NUMBER")
                .put("error","INVALID_NUMBER: "+path+".arg 固定值不是有效数字，请核对常量格式或比较方式");
        String code="INVALID_NUMBER";
        if("group".equals(step.op())){
            code="GROUP_INVALID_NUMBER";
            for(int i=0;i<step.metrics().size();i++){
                var metric=step.metrics().get(i);
                if(field.equals(metric.field())&&Set.of("sum","avg","min","max").contains(metric.fn())){
                    path+=".metrics["+i+"].field";
                    break;
                }
            }
        }else if("subtotal".equals(step.op()))path+=".match["+step.match().indexOf(field)+"]";
        else path+=field.equals(step.field())?".field":".arg";
        return counts(result,preview,step.input(),field,engine.numberIssue(step.input(),field),code,path);
    }
    static ObjectNode sumFailure(Plan plan,Preview preview,InvalidSum invalid){
        int index=plan.bindings().indexOf(invalid.binding);
        var result=JsonNodeFactory.instance.objectNode().put("failedBinding",index);
        counts(result,preview,invalid.binding.input(),invalid.binding.field(),invalid.counts,
                "INVALID_NUMBER","bindings["+index+"] 求和列");
        if(plan.split()!=null)result.withObject("/numberIssue").put("scope","failedGroup");
        return result;
    }
    private static ObjectNode counts(ObjectNode result,Preview preview,String input,String field,NumberIssue stats,String code,String path){
        var detail=result.putObject("numberIssue").put("totalRows",stats.totalRows()).put("blankRows",stats.blankRows())
                .put("nonNumericRows",stats.nonNumericRows()).put("cleanableRows",stats.cleanableRows());
        for(int i=0;i<preview.stages().size();i++){
            var stage=preview.stages().get(i);
            if(!stage.name().equals(input))continue;
            int column=stage.fields().indexOf(field);
            if(column>=0){
                detail.put("stage",i+1).put("column",column+1);
                if(field.equals(safeName(field)))detail.put("field",field);
            }
            break;
        }
        String summary="共 "+stats.totalRows()+" 行，空白 "+stats.blankRows()+" 行，非数字 "+stats.nonNumericRows()+" 行";
        if(stats.cleanableRows()>0){
            summary+="，其中可清理 "+stats.cleanableRows()+" 行";
            detail.put("hint","如需清理数值格式，请提示用户开启该选项或核对原表。");
        }
        return result.put("errorCode",code).put("error",code+": "+path+" 包含空值或非数字（"+summary+"）。请核对取值列与用户指定的筛选，不要自行删行或填零");
    }
    // Use the actual merged step and its input schema, never a name parsed from a row error.
    static String stepIssue(Plan plan,Preview preview,int index){
        var step=plan.steps().get(index);
        String prefix=step.name()+" · ",raw=preview.error();
        if(!raw.startsWith(prefix))return null;
        String reason=raw.substring(prefix.length()),path="steps["+index+"]";
        int origin=reason.lastIndexOf(" 行附近 · ");
        if(origin>=0&&Set.of("calc","filter","if").contains(step.op()))
            reason=reason.substring(origin+" 行附近 · ".length());
        if("calc".equals(step.op())&&reason.startsWith("除数为零"))
            return "DIVISION_BY_ZERO: "+path+".arg 除数为零，请核对分母与已确认的处理规则，不要删行或填零";
        if(reason.startsWith("「"+step.field()+"」包含无效日期")){
            for(var stage:preview.stages())if(stage.name().equals(step.input())){
                int n=stage.fields().indexOf(step.field());
                if(n>=0)return "INVALID_DATE: "+path+".field 输入表第 "+(n+1)+" 列包含无效日期，请核对日期列和格式";
            }
        }
        if("join".equals(step.op())){
            String hint="，请用 inspect_key_relationship 核对两侧键和基数，禁止擅自展开、去重或删行";
            if(reason.startsWith("右表关联键重复"))return "JOIN_RIGHT_DUPLICATE: "+path+".match 右表关联键重复"+hint;
            if(reason.startsWith("右表关联键为空"))return "JOIN_RIGHT_EMPTY: "+path+".match 右表关联键为空"+hint;
            if(reason.startsWith("左表存在重复匹配"))return "JOIN_LEFT_DUPLICATE: "+path+".keys 左表存在重复匹配"+hint;
        }
        if("formula".equals(step.op())){
            String hint="，可按原口径拆为 calc、if 或用户已确认的 filter";
            if(reason.contains("公式不支持")||reason.startsWith("请用 [列名]"))
                return "FORMULA_UNSUPPORTED: "+path+".arg 公式不支持"+hint;
            if(reason.contains("公式计算错误")||reason.contains("公式错误")||reason.contains("无法计算"))
                return "FORMULA_CALC_ERROR: "+path+".arg 公式计算错误"+hint;
        }
        return null;
    }
    static String stepAdvice(String code){
        return switch(code){
            case "DIVISION_BY_ZERO" -> "除数为零，请核对分母并说明零值的处理规则";
            case "INVALID_DATE" -> "日期列含无效日期，请核对取值列和日期格式";
            case "FORMULA_UNSUPPORTED" -> "公式不支持，请提供等价的计算规则";
            case "FORMULA_CALC_ERROR" -> "公式计算错误，请核对引用列和计算条件";
            case "JOIN_RIGHT_DUPLICATE" -> "右表关联键重复，请确认唯一匹配方式";
            case "JOIN_RIGHT_EMPTY" -> "右表关联键为空，请补充匹配依据";
            case "JOIN_CONFIRMATION" -> "多对多关联会重复明细，请确认各组的分配规则";
            case "JOIN_LEFT_DUPLICATE" -> "左表存在重复匹配，请确认关联列与匹配方式";
            default -> null;
        };
    }
    static String formulaIssue(Plan plan,Preview preview,int index){
        var step=plan.steps().get(index);
        if(!"formula".equals(step.op())||!preview.error().startsWith(step.name()+" · "))return null;
        var missing=MISSING_REF.matcher(preview.error().substring((step.name()+" · ").length()));
        if(!missing.matches())return null;
        // A bracketed token could be a value. Only repeat a name independently
        // observed in the workbook schema. Never quote a stage name or formula.
        String field=safeName(missing.group(1));
        boolean known=!field.isEmpty()&&preview.stages().stream().anyMatch(s->s.fields().contains(field));
        String reference=known?"「"+field+"」":"第 "+missing.group(2)+" 个列引用";
        String issue="FORMULA_MISSING_COLUMN: 第 "+(index+1)+" 步公式的"+reference+"在输入表中找不到";
        for(int i=0;i<preview.stages().size();i++){
            var stage=preview.stages().get(i);
            if(!stage.name().equals(step.input()))continue;
            int sources=plan.sources().size();
            String input=i<sources?"第 "+(i+1)+" 张源表":"第 "+(i+1-sources)+" 步的结果";
            var columns=stage.fields().stream().map(RepairPrompt::safeName).filter(s->!s.isEmpty()).limit(8).toList();
            return issue+"。请核对"+input+(columns.isEmpty()?"":"，可用列有 "+String.join("、",columns)+(stage.fields().size()>columns.size()?" 等":""));
        }
        return issue;
    }
    private static ArrayNode names(JsonNode list){
        var result=JsonNodeFactory.instance.arrayNode();
        if(list.isArray())for(var item:list){
            String value=safeName(item.asText(""));
            if(item.isTextual()&&!value.isEmpty())result.add(value);
            if(result.size()==64)break;
        }
        return result;
    }
    private static ObjectNode columns(JsonNode map,Set<String> stages){
        var result=JsonNodeFactory.instance.objectNode();
        map.fields().forEachRemaining(e->{
            String key=safeName(e.getKey());
            if(stages.contains(key)&&e.getValue().isArray()&&result.size()<56)result.set(key,names(e.getValue()));
        });
        return result;
    }
    private static ObjectNode item(JsonNode source,boolean nested){
        var result=JsonNodeFactory.instance.objectNode();
        for(String key:List.of("name","input","right","field","as","sheet")){
            String value=safeName(source.path(key).asText(""));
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
                String stage=safeName(e.getKey()),field=safeName(e.getValue().asText(""));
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
    // Only emit fixed phrases. Even a quoted argument present in the patch can be a customer value.
    private static final List<String> REASONS=List.of(
            "全部筛为 0 行","名称须为 1 至 80 个字符","包含空值或非数字","数字超出支持范围","包含无效日期","请指定 1–",
            "含公式或错误","列名映射后存在重复列","存在重复列","找不到所选表头行","请选择有效工作表","表头行须在 1–100 之间",
            "单个数据源最多","选择工作簿","每次最多处理 64 份文件","文件合计最多 100 MB","同一数据源内重复上传了相同文件",
            "找不到工作表","表头不一致","对应列缺少表头","加工数据过多","请填写至少一个比较值","请选择有效的比较方式",
            "拼接结果过长","除数为零","不支持的计算方式","请选择计算方式","请选择比较方式","计算值过长",
            "金额、摘要和分组列不能重复","流水分组列不能为空","请设置分组列","请添加汇总指标","无效的汇总方式",
            "两侧关联字段数量不同","请选择关联方式","右表关联键为空","右表关联键重复","左表存在重复匹配","关联展开后行数或单元格过多",
            "最多支持八层小计","分组、金额和小计标签请选择不同列","小计展开超过行数上限","追加需要两张不同且列名一致的表",
            "请选择排序方式","请选择重复时保留的行","去重列含空值","未知加工步骤","请选择输出字段","字段名重复","工作表名称重复","名称重复",
            "请使用新的试算实例","请配置 1–16 个数据源","数据源与文件组不一致","最多 40 步、8 张输出表","请设置数据源","请设置步骤","请添加输出表","请设置输出",
            "一次最多拆分 2000 个文件","所有分组均已被排除","拆分主表没有数据","在同一组内必须有唯一的非空值","请在导出设置中选择流水号规则",
            "文件名补零位数应为 1 至 60，例如 {分组:02}","文件名引用了拆分主表中不存在的列，请核对列名",
            "请选择填入方式","请先标注模板中的取值位置","请检查命名规则中的花括号","文件名不能为空","请选择有效的预览文件","生成的 Excel 合计超过 256 MB",
            "标注缺少工作表、位置或字段","标注范围为前 100 行、64 列","明细展开后超过 100000 行","明细样板行不支持合并区域",
            "请选择 1–500 个模板单元格进行标注","找不到模板工作表","请保留模板公式，改选空白格","重复标注","合并区域请标注左上角",
            "明细必须来自同一张表","展开后单元格过多","同一明细行只能使用逐行填入","请上传标注对应的 Excel 模板","模板填充失败",
            "公式不支持","无法计算，请检查函数或引用范围","公式计算错误","请输入本行公式","请用 [列名]","公式找不到列","公式无效，请检查括号、列名和函数",
            "无法计算，请检查公式","公式错误","找不到列","缺少必需列","找不到输入表","拆分字段冲突","主表未列出","拆分字段","拆分主表","分组列");
    static String errorCode(String description){
        String prefix=description.split(":",2)[0];
        if(prefix.matches("[a-zA-Z0-9_]+"))return prefix.toUpperCase(Locale.ROOT);
        if(description.contains("除数为零"))return "DIVISION_BY_ZERO";
        if(description.contains("包含无效日期"))return "INVALID_DATE";
        if(description.contains("公式不支持"))return "FORMULA_UNSUPPORTED";
        if(description.contains("公式计算错误")||description.contains("公式错误"))return "FORMULA_CALC_ERROR";
        if(description.contains("右表关联键重复"))return "JOIN_RIGHT_DUPLICATE";
        if(description.contains("右表关联键为空"))return "JOIN_RIGHT_EMPTY";
        if(description.contains("左表存在重复匹配"))return "JOIN_LEFT_DUPLICATE";
        if(description.contains("包含空值或非数字")||description.contains("不是有效数字"))return "INVALID_NUMBER";
        if(description.contains("公式"))return description.contains("模板")?"LAYOUT_FORMULA_CELL":"FORMULA_INVALID";
        if(description.contains("合并区域"))return "LAYOUT_MERGED_CELL";
        if(description.contains("明细"))return "LAYOUT_DETAIL_INVALID";
        if(description.contains("标注")||description.contains("模板"))return "LAYOUT_INVALID";
        if(description.contains("排序"))return "SORT_INVALID";
        if(description.contains("关联")||description.contains("匹配"))return "JOIN_INVALID";
        if(description.contains("拆分")||description.contains("主表"))return "SPLIT_INVALID";
        if(description.contains("汇总")||description.contains("分组"))return "GROUP_INVALID";
        if(description.contains("找不到列"))return "FIELD_NOT_FOUND";
        if(description.contains("找不到输入表"))return "INPUT_NOT_FOUND";
        if(description.contains("计算")||description.contains("除数"))return "CALC_INVALID";
        return "TRIAL_VALIDATION";
    }
    static String description(String error,ObjectNode failed){
        String text=Objects.toString(error,"");
        if(text.matches("(invalid_section|missing_item_key|invalid_array|invalid_object_entry|invalid_text_entry|unexpected_op):(steps|sources|bindings|outputs)([.](columns|metrics|match|keys))?"))return text;
        String hint=switch(text){
            case "invalid_ledger_arg"->"ledger 缺少摘要列 arg";
            case "invalid_ledger_fields"->"ledger 缺少分组 keys 或金额 field";
            case "invalid_join_right"->"join 缺少右表 right";
            case "invalid_join_keys"->"join 需提供左右关联列 keys 和 match";
            case "invalid_calc_fn"->"calc 的 fn 必须是 add/sub/mul/div/concat/coalesce 之一，条件表达式可用 formula";
            case "invalid_calc_arg"->"calc 缺少第二个操作数 arg，应为列名或用户指定的固定值，使用固定值需设 constant:true";
            case "invalid_arguments"->"请提交单个完整补丁对象";
            case "invalid_split"->"拆分需提供主表 input、字段 field 和有效的 keys 映射";
            case "invalid_binding"->"标注需提供 cell、input、field 和 first/sum/count/rows 之一";
            case "invalid_op"->"未知步骤 op";
            case "invalid_comparison_fn"->"filter/if 比较方式 fn 无效";
            case "invalid_group_metric"->"group 需提供 metrics 和有效聚合 fn";
            case "response_too_long"->"方案超过当前模型输出限制";
            case "missing_message"->"缺少 message";
            default->null;
        };
        if(hint!=null)return text+": "+hint;
        if(text.contains("找不到输入表")){
            for(var step:failed.path("steps"))if("join".equals(step.path("op").asText())&&
                    text.contains("找不到输入表「"+step.path("right").asText()+"」"))return "JOIN_RIGHT: 找不到右表，请核对 right 和步骤顺序";
            if(text.contains("找不到输入表「"+failed.at("/split/input").asText()+"」"))return "SPLIT_INPUT: 找不到拆分主表";
            for(String section:List.of("steps","outputs","bindings")){
                var items=failed.path(section);
                String label=switch(section){case "steps"->"加工步骤";case "outputs"->"输出表";default->"标注";};
                for(int i=0;i<items.size();i++){
                    var input=items.get(i).path("input");
                    if(!input.isTextual()||!text.contains("找不到输入表「"+input.asText()+"」"))continue;
                    return "INPUT_NOT_FOUND: 第 "+(i+1)+" 个"+label+"找不到输入表，请核对 "+section+"["+i+"].input，必须逐字使用数据源名或前面已定义的步骤名";
                }
            }
        }
        if(text.contains("选择对应的拆分字段"))return "SPLIT_KEYS: 请在 split.keys 中按各取值表的实际列名配置映射，键为取值表或步骤名，值为该表对应列名";
        if(text.contains("分组、金额和小计标签请选择不同列"))
            return "SUBTOTAL_COLUMNS: subtotal 会插入分组小计行，keys、match、field 必须是互不重叠的列。若用户只要明细和一个合计格，请移除 subtotal，逐行格和合计格引用同一份处理后的明细，合计格直接用 mode=sum";
        if(text.contains("拆分字段")&&text.contains("存在空值"))return "SPLIT_EMPTY: 拆分字段存在空值，请检查发生空值的取值表、表尾非明细行及关联未命中行。不要将其他表的列名加入本表";
        if(text.contains("流水分组列不能为空"))return "LEDGER_EMPTY_KEY: 流水分组列不能为空，请检查关联后未匹配的记录；如仅保留匹配行，按关联后能识别匹配的列筛选，再排序并计算流水";
        if(text.contains("包含空值或非数字"))return legacyNumber(text,failed);
        if(text.contains("找不到列「")){
            // Return a path in the submitted schema, never an arbitrary workbook string.
            for(String section:List.of("steps","bindings","outputs")){
                var items=failed.path(section);
                for(int i=0;i<items.size();i++){
                    var item=items.path(i);
                    for(String key:List.of("field","arg","keys","match","metrics","columns")){
                        var part=item.path(key);
                        for(int n=0;n<(part.isArray()?part.size():1);n++){
                            var value=part.isArray()?part.path(n):part;
                            var field=value.isObject()?value.path("field"):value;
                            if(key.equals("arg")&&field.isTextual()&&text.contains("找不到列「"+field.asText()+"」")&&
                                    Set.of("filter","if","calc").contains(item.path("op").asText()))
                                return "FIELD_NOT_FOUND: steps["+i+"].arg 被当成列名，但输入表没有此列。比较固定值或列表请设 constant:true，列间比较才设为 false 并核对列名";
                            if(field.isTextual()&&text.contains("找不到列「"+field.asText()+"」"))
                                return "FIELD_NOT_FOUND: 找不到列，请检查 "+section+"["+i+"]."+key+(part.isArray()?"["+n+"]":"")+
                                        "（下标从 0 开始），请核对本步骤输入表的实际字段";
                        }
                    }
                }
            }
        }
        if(text.contains("主表未列出"))
            return "SPLIT_UNMATCHED_GROUP: 子表含拆分主表未列出的分组，请检查 split.input（须含全部分组）与 split.keys，或先筛选剔除无关行";
        if(text.contains("请指定 1–"))return "INVALID_KEYS: 请选择有效的字段列表";
        for(String reason:REASONS)if(text.contains(reason))return reason;
        return "TRIAL_FAILED: 请检查工作簿格式及步骤参数类型";
    }
    // Older browser retries have only a text diagnostic. Use the last quoted operand
    // and a known step prefix. Ambiguous matches cannot justify a specific path.
    private static String legacyNumber(String text,ObjectNode failed){
        String prefix=text.substring(0,text.lastIndexOf("包含空值或非数字"));
        var steps=failed.path("steps");
        int named=-1;
        for(int i=0;i<steps.size();i++){
            String name=steps.path(i).path("name").asText("");
            if(!name.isEmpty()&&text.startsWith(name+" · "))named=i;
        }
        var paths=new LinkedHashSet<String>();
        for(int i=0;i<steps.size();i++){
            if(named>=0&&i!=named)continue;
            var step=steps.path(i);
            String op=step.path("op").asText(""),path="steps["+i+"]";
            if("group".equals(op)){
                var metrics=step.path("metrics");
                for(int n=0;n<metrics.size();n++){
                    var metric=metrics.path(n);
                    if(Set.of("sum","max","min","avg").contains(metric.path("fn").asText())&&quoted(prefix,metric.path("field"))){
                        paths.add(path+".metrics["+n+"].field");
                        break;
                    }
                }
            }else if("subtotal".equals(op)){
                var match=step.path("match");
                for(int n=0;n<match.size();n++)if(quoted(prefix,match.path(n)))paths.add(path+".match["+n+"]");
            }else if(Set.of("ledger","reconcile","sort","calc","filter","if").contains(op)){
                if(quoted(prefix,step.path("field")))paths.add(path+".field");
                else if(Set.of("calc","filter","if").contains(op)&&(prefix.endsWith("「比较值」")||quoted(prefix,step.path("arg"))))
                    paths.add(path+".arg");
            }
        }
        var bindings=failed.path("bindings");
        if(named<0)for(int i=0;i<bindings.size();i++){
            var mark=bindings.path(i);
            if("sum".equals(mark.path("mode").asText())&&quoted(prefix,mark.path("field")))paths.add("bindings["+i+"]");
        }
        if(paths.size()!=1)return "INVALID_NUMBER: 输入包含空值或非数字，请核对运算列和固定值";
        String path=paths.iterator().next();
        String code=path.contains(".metrics[")?"GROUP_INVALID_NUMBER":"INVALID_NUMBER";
        return code+": "+path+" 的输入包含空值或非数字，请核对列、固定值和已确认的筛选，不要自行删行或填零";
    }
    private static boolean quoted(String prefix,JsonNode field){
        return field.isTextual()&&prefix.endsWith("「"+field.asText()+"」");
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
        if(prompt.length()>3_000_000)throw new IOException();
        return prompt;
    }
}
