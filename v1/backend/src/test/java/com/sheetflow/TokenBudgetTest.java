package com.sheetflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TokenBudgetTest {
    private final ObjectMapper json=new ObjectMapper();
    @Test void usageIsSharedAcrossPhasesAndLimitsTheNextRequest()throws Exception{
        var limits=new ModelLimits(4096,2048,6000,120,5,true,true,true);
        var budget=new TokenBudget(limits);
        assertEquals(1096,budget.allowance(3000));
        budget.record(json.readTree("{\"usage\":{\"total_tokens\":3210}}"),100);
        budget.record(json.readTree("{\"prompt_eval_count\":900,\"eval_count\":100}"),10);
        assertEquals(4210L,budget.snapshot().get("used"));
        assertEquals(false,budget.snapshot().get("estimated"));
        assertEquals(790,budget.allowance(1000));
        assertEquals("token_budget",assertThrows(IOException.class,()->budget.allowance(1790)).getMessage());
        budget.record(json.createObjectNode(),50);
        assertEquals(true,budget.snapshot().get("estimated"));
        assertEquals(3,budget.snapshot().get("calls"));
    }
    @Test void budgetCarriesOverBetweenAnswersAndCanBeExtended()throws Exception{
        var limits=new ModelLimits(4096,2048,6000,120,5,true,true,true);
        var previous=json.readTree("{\"used\":5900,\"budget\":6000,\"calls\":2}");
        var next=new TokenBudget(limits);
        next.resume(previous,false);
        assertThrows(IOException.class,()->next.allowance(150));
        next.resume(previous,true);
        assertEquals(2048,next.allowance(150));
        assertEquals(6100L,next.snapshot().get("remaining"));
    }
    @Test void strictContextAndInvalidSettingsAreRejected(){
        var budget=new TokenBudget(new ModelLimits(4096,2048,6000,120,5,false,false,false));
        assertEquals("context_limit",assertThrows(IOException.class,()->budget.allowance(3000)).getMessage());
        assertThrows(IllegalArgumentException.class,()->new ModelLimits(4096,4096,6000,120,5,true,true,true));
    }
    @Test void pagePromptKeepsOriginalNumbersAndFiltersPreviousBindings()throws Exception{
        var facts=(ObjectNode)json.readTree("""
            {"pages":{"P1":"封面","P3":"流水"},"targets":{"P1!B3":"客户","P3!D8":"金额"},
             "mustFill":["P3!D8"],"mustKeep":["P1!A1"],
             "previousDelivery":{"fills":[{"at":"P1!B3"},{"at":"P3!D8"}]}}
            """);
        var pages=DesignPlanner.pageFacts(facts);
        assertEquals(2,pages.size());
        assertEquals("金额",pages.get("P3").at("/targets/P3!D8").asText());
        assertEquals(1,pages.get("P3").path("targets").size());
        assertTrue(pages.get("P3").path("mustKeep").isEmpty());
        assertEquals("P3!D8",pages.get("P3").at("/previousDelivery/fills/0/at").asText());
        assertEquals(2,facts.at("/previousDelivery/fills").size());
    }
    @Test void truncatedDeliveryRecoversByPageAndMergesOnce()throws Exception{
        var facts=(ObjectNode)json.readTree("""
            {"pages":{"P1":"封面","P3":"流水"},"targets":{"P1!B3":"客户","P3!D8":"金额"}}
            """);
        var host=mock(DesignPlanner.Host.class);
        when(host.staged()).thenReturn(true);
        when(host.generate(anyString(),anyList(),any())).thenThrow(new IOException("truncated"))
                .thenReturn("""
                    {"version":1,"outputs":[],"fills":[{"at":"P1!B3","from":"S1","column":"客户","mode":"first"}]}
                    ""","""
                    {"version":1,"outputs":[],"fills":[{"at":"P3!D8","from":"S1","column":"金额","mode":"sum"}]}
                    """);
        var planner=new DesignPlanner(json,null,host,facts,false,false,GroupingDecision.read(facts,null,"",""),null);
        var schema=DesignProtocol.delivery(List.of("S1"),true,false);
        var result=planner.fillPages("标注","",schema,facts,false);
        assertEquals(2,result.path("fills").size());
        assertEquals("P3!D8",result.at("/fills/1/at").asText());
        assertEquals(1,schema.at("/properties/fills/minItems").asInt());
        verify(host,times(3)).generate(anyString(),anyList(),any());
    }
}
