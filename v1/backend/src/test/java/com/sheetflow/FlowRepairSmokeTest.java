package com.sheetflow;

import com.sheetflow.excel.FlowEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlowRepairSmokeTest {
    @Test void ollamaRepairsWrongGroupingColumn()throws Exception{
        Assumptions.assumeTrue("1".equals(System.getenv("SHEETFLOW_LIVE_REPAIR")) || "1".equals(System.getenv("XZF_LIVE_REPAIR")));
        var json=new ObjectMapper();
        int port=Integer.parseInt(System.getenv().getOrDefault("SHEETFLOW_REPAIR_PORT",System.getenv().getOrDefault("XZF_REPAIR_PORT","11434")));
        assertTrue(port>0&&port<=65535&&port!=18766&&port!=13306);
        var isolated=new ModelClient(json){
            @Override Model active(long id,String fallback){
                return new Model("OLLAMA","http://127.0.0.1:"+port,fallback,null);
            }
        };
        var assistant=new FlowAssistant(json,isolated,"qwen3.6:35b-mlx");
        var request=json.readTree("""
            {"threadId":"smoke","runId":"repair","messages":[{"role":"user","content":"按客户编号汇总金额"}],
             "state":{"plan":{"sources":[{"name":"订单","header":1}],"steps":[],"outputs":[]},
             "fields":{"订单":["客户编号","金额"]},"confirmed":["按客户编号汇总金额"],
             "repair":{"attempt":1,"error":"汇总 · 找不到列「客户编码」，请核对表头","availableColumns":{"订单":["客户编号","金额"]},
             "failedProposal":{"steps":[{"name":"汇总","op":"group","input":"订单","keys":["客户编码"],
             "metrics":[{"field":"金额","as":"合计","fn":"sum"}]}],"outputs":[{"sheet":"结果","input":"汇总","columns":[]}]}}}}
            """);
        String events=assistant.run(request);
        var line=events.lines().filter(l->l.contains("\"proposal\"")).findFirst().orElseThrow();
        var proposal=json.readTree(line.substring(6)).at("/snapshot/proposal");
        System.out.println("qwen3.6:35b-mlx repair "+proposal);
        assertEquals("propose",proposal.path("mode").asText());
        var plan=request.withObject("/state/plan");
        for(String key:List.of("steps","outputs","bindings","split"))if(proposal.has(key))plan.set(key,proposal.get(key));
        assertEquals("客户编号",plan.at("/steps/0/keys/0").asText());
        var file=new FlowEngine.Upload("synthetic.csv","客户编号,金额\nA,1200\nA,300\n".getBytes(StandardCharsets.UTF_8));
        var trial=new FlowEngine().run(json.treeToValue(plan,FlowEngine.Plan.class),List.of(List.of(file)));
        assertNull(trial.error());
        assertEquals(List.of("A","1500"),trial.outputs().get(0).rows().get(0).values());
    }
}
