package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.FlowEngine.Plan;
import java.util.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class RuleProtectionTest {
    private final ObjectMapper json=new ObjectMapper();
    private final Plan original;
    private final ObjectNode pattern=target("pattern","");
    private final ObjectNode split=target("split","");
    private final ObjectNode detail=target("binding","明细").put("cell","B2");
    private final ObjectNode output=target("output","结果");
    private final ObjectNode subtotal=target("step","小计");

    RuleProtectionTest()throws Exception{
        original=json.readValue("""
            {"sources":[{"name":"流水","header":1},{"name":"映射","header":1},{"name":"名单","header":1}],
             "steps":[{"name":"左","input":"流水","op":"filter","field":"类型","fn":"eq","arg":"A","constant":true},
                      {"name":"右","input":"映射","op":"filter","field":"状态","fn":"eq","arg":"启用","constant":true},
                      {"name":"主表","input":"名单","op":"sort","field":"编号","fn":"asc"},
                      {"name":"旁支","input":"流水","op":"sort","field":"日期","fn":"asc"},
                      {"name":"关联","input":"左","right":"右","op":"join","keys":["客户"],"match":["代码"]},
                      {"name":"小计","input":"关联","op":"ledger","keys":["客户"],"field":"金额","arg":"摘要"}],
             "outputs":[{"sheet":"结果","input":"小计","columns":[]},{"sheet":"列表","input":"主表","columns":[]}],
             "bindings":[{"sheet":"明细","cell":"B2","input":"小计","field":"摘要","mode":"rows"},
                         {"sheet":"明细","cell":"C2","input":"小计","field":"金额","mode":"rows"},
                         {"sheet":"明细","cell":"A1","mode":"serial","field":"单"}],
             "split":{"input":"主表","field":"编号","pattern":"{分组}","keys":{"小计":"组","旁支":"组"},"serialRule":"流水号1"}}
            """,Plan.class);
    }
    private ObjectNode target(String type,String name){
        return json.createObjectNode().put("type",type).put("name",name);
    }
    private Plan edit(Plan plan,Consumer<ObjectNode> change)throws Exception{
        ObjectNode n=json.valueToTree(plan);
        change.accept(n);
        return json.treeToValue(n,Plan.class);
    }
    private static ObjectNode at(ObjectNode plan,String pointer){return (ObjectNode)plan.at(pointer);}
    private static ArrayNode list(ObjectNode plan,String name){return (ArrayNode)plan.path(name);}
    private String locked(Plan proposed,ObjectNode key){
        return RuleProtection.problem(original,proposed,json.createArrayNode().add(key),null);
    }
    private static void swap(ArrayNode rows){
        var first=rows.get(0);
        rows.set(0,rows.get(1));
        rows.set(1,first);
    }
    @Test void namingOnlyForbidsHiddenEditsReordersAndRemovals()throws Exception{
        var renamed=edit(original,p->at(p,"/split").put("pattern","{序号:03}_{分组}"));
        assertThat(RuleProtection.problem(original,renamed,json.createArrayNode().add(split).add(detail),pattern)).isNull();
        assertThat(locked(renamed,pattern)).startsWith("LOCKED_RULE:");
        List<Consumer<ObjectNode>> extras=List.of(
                p->at(p,"/split").put("field","客户"), p->at(p,"/split/keys").put("小计","客户"),
                p->at(p,"/split").put("serialRule","另一规则"),p->p.put("serialRule","另一规则"),
                p->p.put("instructions","替换要求"),p->at(p,"/sources/0").put("header",2),
                p->swap(list(p,"steps")),p->swap(list(p,"outputs")),
                p->list(p,"steps").remove(3),p->at(p,"/steps/1").put("arg","停用"),
                p->list(p,"outputs").remove(1),p->at(p,"/bindings/0").put("field","客户"),
                p->list(p,"bindings").remove(1),p->list(p,"bindings").insert(0,p.at("/bindings/1").deepCopy()),
                p->list(p,"outputs").addObject().put("sheet","新表").put("input","流水"));
        for(var extra:extras)
            assertThat(RuleProtection.problem(original,edit(renamed,extra),null,pattern)).startsWith("EDIT_SCOPE:");
    }
    @Test void locksCoverBothSidesOfEveryTwoInputOperationAndIndirectConsumers()throws Exception{
        for(String op:List.of("join","append","reconcile")){
            var base=edit(original,p->at(p,"/steps/4").put("op",op));
            for(String upstream:List.of("/steps/0","/steps/1")){
                var changed=edit(base,p->at(p,upstream).put("arg","修改"));
                for(var lock:List.of(subtotal,output,detail,split))
                    assertThat(RuleProtection.problem(base,changed,json.createArrayNode().add(lock),null))
                            .as("%s %s %s",op,upstream,lock).startsWith("LOCKED_RULE:");
            }
        }
        var side=edit(original,p->at(p,"/steps/3").put("fn","desc"));
        assertThat(locked(side,detail)).isNull();
        assertThat(locked(side,output)).isNull();
        assertThat(locked(side,subtotal)).isNull();
        assertThat(locked(side,split)).startsWith("LOCKED_RULE:");
        assertThat(locked(edit(original,p->at(p,"/sources/1").put("sheet","改表")),detail)).startsWith("LOCKED_RULE:");
    }
    @Test void mappedRangeAndPrimaryAreProtectedWithoutPinningUnrelatedKeys()throws Exception{
        List<Consumer<ObjectNode>> edits=List.of(
                p->at(p,"/split").put("field","新组"),p->at(p,"/split/keys").put("小计","别组"),
                p->at(p,"/split/keys").remove("小计"),p->at(p,"/steps/2").put("fn","desc"),
                p->p.remove("split"));
        for(var action:edits){
            var changed=edit(original,action);
            for(var lock:List.of(detail,output,split))assertThat(locked(changed,lock)).startsWith("LOCKED_RULE:");
            assertThat(locked(changed,subtotal)).isNull();
        }
        var side=edit(original,p->at(p,"/split/keys").put("旁支","其他列"));
        assertThat(locked(side,detail)).isNull();
        assertThat(locked(side,output)).isNull();
        var reordered=edit(original,p->at(p,"/split").putObject("keys").put("旁支","组").put("小计","组"));
        assertThat(locked(reordered,split)).isNull();
        assertThat(RuleProtection.problem(original,reordered,null,pattern)).isNull();
    }
    @Test void bindingsAreKeyedByCellAndSerialFillsTrackTheEffectiveRule()throws Exception{
        var neighbor=edit(original,p->at(p,"/bindings/1").put("field","贷方"));
        assertThat(locked(neighbor,detail)).isNull();
        var replaced=edit(original,p->at(p,"/bindings/0").put("field","贷方"));
        assertThat(locked(replaced,detail)).startsWith("LOCKED_RULE:");
        var serial=target("binding","明细").put("cell","A1");
        var changed=edit(original,p->at(p,"/split").put("serialRule","新规则"));
        assertThat(locked(changed,serial)).startsWith("LOCKED_RULE:");
        assertThat(locked(changed,detail)).isNull();
        var unsplit=edit(original,p->{p.remove("split");p.put("serialRule","原规则");});
        var other=edit(unsplit,p->p.put("serialRule","新规则"));
        assertThat(RuleProtection.problem(unsplit,other,json.createArrayNode().add(serial),null)).startsWith("LOCKED_RULE:");
    }
    @Test void effectiveDeletesAndReordersCannotBypassLocks()throws Exception{
        ObjectNode tree=json.valueToTree(original);
        TemplateEdits.apply(tree,json.readTree("""
             {"remove":{"outputs":["结果"],"bindings":[{"sheet":"明细","cell":"B2"}],"steps":["小计"],"split":true}}
             """));
        var deleted=json.treeToValue(tree,Plan.class);
        for(var lock:List.of(output,detail,subtotal,split,pattern))assertThat(locked(deleted,lock)).startsWith("LOCKED_RULE:");
        var reordered=edit(original,p->swap(list(p,"steps")));
        assertThat(locked(reordered,target("step","左"))).startsWith("LOCKED_RULE:");
        assertThat(locked(reordered,subtotal)).isNull();
        assertThat(locked(edit(original,p->list(p,"steps").remove(3)),subtotal)).isNull();
        assertThat(locked(edit(original,p->swap(list(p,"outputs"))),output)).startsWith("LOCKED_RULE:");
    }
    @Test void aPermittedScopedChangeStillHonorsOtherLocks()throws Exception{
        var left=target("step","左");
        var change=edit(original,p->at(p,"/steps/0").put("arg","B"));
        assertThat(RuleProtection.problem(original,change,null,left)).isNull();
        assertThat(RuleProtection.problem(original,change,json.createArrayNode().add(detail),left)).startsWith("LOCKED_RULE:");
        var remap=edit(original,p->at(p,"/split/keys").put("小计","别组"));
        assertThat(RuleProtection.problem(original,remap,null,split)).isNull();
        assertThat(RuleProtection.problem(original,remap,json.createArrayNode().add(detail),split)).startsWith("LOCKED_RULE:");
        assertThat(RuleProtection.problem(original,remap,null,null)).isNull();
    }
}
