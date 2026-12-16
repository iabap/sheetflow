package com.sheetflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

class TemplateEditsTest {
    private final ObjectMapper json=new ObjectMapper();
    private ObjectNode draft()throws IOException{
        return (ObjectNode)json.readTree("""
            {"steps":[{"name":"先算","op":"sort","input":"表"},
                      {"name":"再算","op":"sort","input":"先算"},
                      {"name":"旁路","op":"sort","input":"表"}],
             "outputs":[{"sheet":"输出","input":"再算"},{"sheet":"旁表","input":"旁路"}],
             "bindings":[{"sheet":"甲","cell":"A1"},{"sheet":"乙","cell":"A1"}],
             "split":{"input":"表","field":"分类","serialRule":"编号"}}
            """);
    }
    @Test void explicitRemovalWithoutUpsertsIsAnEditAndPreservesOtherSheetsAndNumbering()throws Exception{
        var plan=draft();
        var patch=FlowAssistant.validate(json,"""
            {"remove":{"steps":["旁路"],"outputs":["旁表"],"bindings":[{"sheet":"甲","cell":"A1"}],"split":true}}
            """);
        assertEquals("propose",patch.path("mode").asText());
        TemplateEdits.apply(plan,patch);
        assertEquals(2,plan.path("steps").size());
        assertEquals(1,plan.path("bindings").size());
        assertEquals("乙",plan.at("/bindings/0/sheet").asText());
        assertEquals("输出",plan.at("/outputs/0/sheet").asText());
        assertFalse(plan.has("split"));
        assertEquals("编号",plan.path("serialRule").asText());
    }
    @Test void editingCanPlaceANewRightInputBeforeItsConsumerAndMoveIndependentSteps()throws Exception{
        var plan=draft();
        ((ObjectNode)plan.at("/steps/1")).put("op","join").put("right","旁路");
        TemplateEdits.apply(plan,json.readTree("{\"steps\":[{\"name\":\"再算\"}]}"));
        assertEquals("旁路",plan.at("/steps/1/name").asText());
        var patch=FlowAssistant.validate(json,"{\"stepOrder\":[\"旁路\",\"先算\",\"再算\"]}");
        TemplateEdits.apply(plan,patch);
        assertEquals("旁路",plan.at("/steps/0/name").asText());
        assertEquals("再算",plan.at("/steps/2/name").asText());
    }
    @Test void rejectsAccidentalDeletionSourceChangesContradictionsAndCycles()throws Exception{
        for(String spec:new String[]{"{\"remove\":{\"sources\":[\"表\"]}}","{\"remove\":{\"steps\":[\"未知\"]}}",
                "{\"remove\":{\"outputs\":[\"输出\"]},\"outputs\":[{\"sheet\":\"输出\",\"input\":\"表\"}]}",
                "{\"stepOrder\":[\"再算\",\"先算\",\"旁路\"]}","{\"stepOrder\":[\"先算\"]}",
                "{\"stepOrder\":[\"先算\",\"再算\",\"先算\"]}"}){
            assertThrows(IOException.class,()->TemplateEdits.apply(draft(),FlowAssistant.validate(json,spec)),spec);
        }
        var cycle=draft();
        ((ObjectNode)cycle.at("/steps/0")).put("input","再算");
        assertThrows(IOException.class,()->TemplateEdits.apply(cycle,json.readTree("{\"steps\":[{}]}")));
    }
    @Test void repairingAnInsertedReconciliationKeepsIndependentOutputsAndLedgerConsumers()throws Exception{
        var fields=json.readTree("""
            {"登记":["对象","协议","批号"],"明细":["对象","协议","币种","单据","单号","日期","冲销","累计","摘要"]}
            """);
        var plan=json.readValue("""
            {"sources":[{"name":"登记","header":1},{"name":"明细","header":1}],
             "steps":[{"name":"排序","op":"sort","input":"明细","field":"日期","fn":"asc"},
                      {"name":"小计","op":"ledger","input":"排序","keys":["对象","协议"],"field":"累计","arg":"摘要"}],
             "outputs":[{"sheet":"清单","input":"登记","columns":[]},{"sheet":"明细页","input":"小计","columns":[]}],
             "bindings":[{"sheet":"明细页","cell":"A1","input":"小计","field":"累计","mode":"rows"},
                         {"sheet":"明细页","cell":"A9","input":"明细","field":"累计","mode":"sum"},
                         {"sheet":"另表","cell":"A9","input":"明细","field":"累计","mode":"sum"}],
             "split":{"input":"登记","field":"批号","keys":{}}}
            """,com.sheetflow.excel.FlowEngine.Plan.class);
        var patch=(ObjectNode)json.readTree("""
            {"steps":[{"name":"清理","op":"reconcile","input":"明细","as":"归属","fn":"matched"}],
             "outputs":[{"sheet":"清单","input":"清理"},{"sheet":"明细页","input":"清理"}],
             "bindings":[{"sheet":"明细页","cell":"A1","input":"清理","field":"累计","mode":"rows"}]}
            """);
        var op=ReconciliationEdit.incomplete(patch,plan);
        assertNotNull(op);
        var choice=(ObjectNode)json.readTree("""
            {"right":"登记","customer":"对象","contract":"协议","group":"虚构","ledger":"小计"}
            """);
        var scoped=patch.deepCopy();
        assertFalse(ReconciliationEdit.apply(json,fields,plan,patch,op,choice));
        assertFalse(op.has("right"));
        assertTrue(ReconciliationEdit.apply(json,fields,plan,patch,op,choice.put("group","批号")));
        assertEquals("登记",patch.at("/outputs/0/input").asText());
        assertEquals("小计",patch.at("/outputs/1/input").asText());
        assertEquals("小计",patch.at("/bindings/0/input").asText());
        assertEquals("排序",patch.at("/steps/1/input").asText());
        assertEquals("清理",patch.at("/steps/2/input").asText());
        assertEquals("归属",patch.at("/steps/1/keys/0").asText());
        assertEquals("归属",patch.at("/split/keys/小计").asText());
        assertEquals("明细",plan.steps().get(0).input());

        assertTrue(ReconciliationEdit.apply(json,fields,plan,scoped,ReconciliationEdit.incomplete(scoped,plan),choice.put("layout","keep")));
        assertTrue(scoped.path("outputs").isEmpty());
        assertEquals(1,scoped.path("bindings").size());
        assertEquals("清理",scoped.at("/bindings/0/input").asText());
        assertEquals("A9",scoped.at("/bindings/0/cell").asText());
        assertEquals("明细页",scoped.at("/bindings/0/sheet").asText());
        assertEquals("归属",scoped.at("/split/keys/清理").asText());
    }
}
