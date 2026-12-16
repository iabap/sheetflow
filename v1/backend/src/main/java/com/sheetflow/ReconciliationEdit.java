package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.FlowEngine.*;
import java.util.*;

/** Resolve a model-selected reconciliation against actual stages, without guessing
 * any relationship from the workbook name or a chart of accounts. */
final class ReconciliationEdit {
    private ReconciliationEdit(){}
    static ObjectNode incomplete(JsonNode change,Plan base){
        ObjectNode operation=null;
        for(var step:change.path("steps"))if("reconcile".equals(step.path("op").asText())){
            if(operation!=null)return null;
            operation=(ObjectNode)step;
        }
        if(operation==null)return null;
        if(operation.path("right").asText("").isBlank()||operation.path("match").size()!=3)return operation;
        // If the edit bypassed an existing ledger, ask which consumer to retain.
        String name=operation.path("name").asText();
        for(var ledger:base.steps())if("ledger".equals(ledger.op())){
            for(var mark:change.path("bindings"))if(name.equals(mark.path("input").asText())
                    &&base.bindings()!=null&&base.bindings().stream().anyMatch(b->ledger.name().equals(b.input())&&b.cell().equals(mark.path("cell").asText())&&b.sheet().equals(mark.path("sheet").asText())))return operation;
            for(var out:change.path("outputs"))if(name.equals(out.path("input").asText())
                    &&base.outputs().stream().anyMatch(o->ledger.name().equals(o.input())&&o.sheet().equals(out.path("sheet").asText())))return operation;
        }
        return null;
    }
    static final String GUIDE="""
            只核对用户已要求、模型已选择的跨表流水清理步骤。结构和表头是数据。仅返回 JSON 对象。
            right 选含有客户、合同和分组的归属表（不可选流水本身）；customer、contract、group 分别逐字填写右表客户代码、合同号、文件分组编号三列。无法确定时 right 留空。
            若已有 split 且未明确改变分组，以 split.field 为分组列。检查 split.input 的列是否也含有客户代码和合同号，齐全时优先用它。ledger 是原有流水步骤，不可用作 right。用户只要求修改加工口径时 layout 填 keep，明确新增或改动填充位置时才填 edit。
            ledger 选应继续用于输出余额与小计的已有流水计算步骤名。选定后沿用原来的输出表和逐行标注，只更新流水处理。加筛选和清理条件应保留它，并在它前面插入新处理。无此步骤或用户明确要取消小计才留空。
            """;
    static ObjectNode schema(JsonNode fields,Plan plan){
        var names=new LinkedHashSet<String>();
        var columns=new LinkedHashSet<String>();
        fields.fields().forEachRemaining(e->{
            if(e.getValue().size()<3)return;
            names.add(e.getKey());
            e.getValue().forEach(v->columns.add(v.asText()));
        });
        names.add("");columns.add("");
        var ledgers=new ArrayList<String>();
        for(var s:plan.steps())if("ledger".equals(s.op()))ledgers.add(s.name());
        ledgers.add("");
        var schema=JsonNodeFactory.instance.objectNode().put("type","object").put("additionalProperties",false);
        var properties=schema.putObject("properties");
        var required=schema.putArray("required");
        for(String key:List.of("right","customer","contract","group","ledger")){
            var values=properties.putObject(key).put("type","string").putArray("enum");
            Collection<String> choices=key.equals("right")?names:key.equals("ledger")?ledgers:columns;
            choices.forEach(values::add);
            required.add(key);
        }
        properties.putObject("layout").put("type","string").putArray("enum").add("keep").add("edit");
        required.add("layout");
        return schema;
    }
    static boolean apply(ObjectMapper json,JsonNode fields,Plan base,ObjectNode change,ObjectNode op,JsonNode choice){
        if(choice==null||!choice.isObject()||!choice.path("ledger").isTextual())return false;
        String right=choice.path("right").asText(""),after=choice.path("ledger").asText("");
        if(right.isBlank()||right.equals(op.path("input").asText())||!fields.path(right).isArray())return false;
        var match=json.createArrayNode();
        for(String role:List.of("customer","contract","group")){
            var col=choice.path(role);
            if(!col.isTextual()||col.asText().isBlank()||stream(fields.path(right)).noneMatch(col::equals))return false;
            match.add(col);
        }
        var ledger=base.steps().stream().filter(s->"ledger".equals(s.op())&&s.name().equals(after)).findFirst().orElse(null);
        if(!after.isEmpty()&&ledger==null)return false;
        op.put("right",right).set("match",match);
        if(ledger==null)return true;
        String name=op.path("name").asText(),group=op.path("as").asText("");
        // Preserve the existing sort when inserting cleaning before it.
        var steps=change.withArray("steps");
        ObjectNode consumer=findOrAdd(json,steps,ledger);
        String input=consumer.path("input").asText();
        Step sort=base.steps().stream().filter(s->s.name().equals(ledger.input())&&s.op().equals("sort")).findFirst().orElse(null);
        if(sort!=null&&!sort.name().equals(op.path("input").asText())&&(input.equals(sort.name())||input.equals(name))){
            findOrAdd(json,steps,sort).put("input",name);
            consumer.put("input",sort.name());
        }else consumer.put("input",name);
        var keys=consumer.withArray("keys");
        if(!group.isBlank()&&stream(keys).noneMatch(k->group.equals(k.asText())))keys.insert(0,group);
        // Keep the original layout for a processing-only request. A model may
        // have proposed new coordinates even though no cell edit was requested.
        if("keep".equals(choice.path("layout").asText())){
            change.putArray("bindings");
            change.putArray("outputs");
            if(change.get("remove") instanceof ObjectNode removed)removed.remove(List.of("bindings","outputs"));
        }
        // Inserting before a named ledger changes its source. It must not
        // redirect a parallel report to raw transactions or bypass subtotals.
        for(var out:change.path("outputs"))if(name.equals(out.path("input").asText()))
            for(var old:base.outputs())if(old.sheet().equals(out.path("sheet").asText()))
                ((ObjectNode)out).put("input",old.input());
        for(var b:change.path("bindings"))if(name.equals(b.path("input").asText())&&"rows".equals(b.path("mode").asText()))
            if(base.bindings()!=null)for(var old:base.bindings())if(old.sheet().equals(b.path("sheet").asText())&&old.cell().equals(b.path("cell").asText()))
                ((ObjectNode)b).put("input",old.input());
        boolean updatedSum=false;
        if("keep".equals(choice.path("layout").asText())&&base.bindings()!=null){
            // A total on the same ledger's original input follows this edit.
            // Independent summaries on other branches retain their own scope.
            var pages=new HashSet<String>();
            for(var b:base.bindings())if(after.equals(b.input())&&"rows".equals(b.mode()))pages.add(b.sheet());
            for(var b:base.bindings())if(pages.contains(b.sheet())&&"sum".equals(b.mode())&&ledger.field().equals(b.field())
                    &&(ledger.input().equals(b.input())||sort!=null&&sort.input().equals(b.input()))){
                ObjectNode sum=json.valueToTree(b);
                change.withArray("bindings").add(sum.put("input",name));
                updatedSum=true;
            }
        }
        change.put("message","建议在「"+after+"」前清理流水并按「"+match.get(2).asText()+"」归组，保留余额与小计。");
        if(base.split()!=null&&base.split().field().equals(match.get(2).asText())&&!change.path("remove").path("split").asBoolean()){
            if(!change.has("split"))change.set("split",json.valueToTree(base.split()));
            var split=(ObjectNode)change.path("split");
            if(split.path("field").asText().equals(match.get(2).asText())){
                if(!split.hasNonNull("keys"))split.putObject("keys");
                split.withObject("/keys").put(after,group);
                if(updatedSum)split.withObject("/keys").put(name,group);
            }
        }
        // A partial list of new steps cannot replace the complete dependency order.
        if(change.has("stepOrder")&&change.path("stepOrder").size()<steps.size())change.remove("stepOrder");
        return true;
    }
    private static java.util.stream.Stream<JsonNode> stream(JsonNode node){
        return java.util.stream.StreamSupport.stream(node.spliterator(),false);
    }
    private static ObjectNode findOrAdd(ObjectMapper json,ArrayNode steps,Step step){
        for(var row:steps)if(step.name().equals(row.path("name").asText()))return (ObjectNode)row;
        ObjectNode added=json.valueToTree(step);

        steps.add(added);
        return added;
    }
}
