package com.company.confirmation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FlowAssistantTest {
    final FlowAssistant assistant=new FlowAssistant(new ObjectMapper(),"unused");

    @Test void acceptsTypedSuggestionWithoutExecutingIt() throws IOException {
        var proposal=assistant.validate("""
            {"message":"按商品汇总","steps":[{"name":"合计","op":"group","input":"明细","keys":["商品"],
              "metrics":[{"field":"金额","fn":"sum","as":"总价"}]}]}
            """);
        assertEquals("group",proposal.at("/steps/0/op").asText());
        assertTrue(proposal.get("outputs").isEmpty());
    }

    @Test void onlyTypedCellBindingsAreAccepted() throws IOException {
        var request="""
            {"message":"建议填入合同号","bindings":[{"sheet":"明细","cell":"A2","input":"底稿","field":"合同号","mode":"rows"}]}
            """;
        assertEquals("A2",assistant.validate(request).at("/bindings/0/cell").asText());
        assertThrows(IOException.class,()->assistant.validate(request.replace("rows","formula")));
        assertThrows(IOException.class,()->assistant.validate(request.replace("A2","A2:B3")));
    }

    @Test void splitProposalsAreTypedAndCannotSupplyFilePaths() throws IOException {
        var suggestion="""
            {"message":"按客户导出","split":{"input":"订单","field":"客户编号","keys":{"收款":"编码"},"pattern":"{分组}_订单"}}
            """;
        assertEquals("编码",assistant.validate(suggestion).at("/split/keys/收款").asText());
        assertThrows(IOException.class,()->assistant.validate(suggestion.replace("pattern","path")));
    }

    @Test void rejectsUnexpectedActionsAndMalformedLists() {
        assertThrows(IOException.class,()->assistant.validate("""
            {"message":"保存","steps":[{"name":"保存","op":"save"}]}
            """));
        assertThrows(IOException.class,()->assistant.validate("""
            {"message":"建议","steps":[{"name":"改名","op":"select","metrics":[null]}]}
            """));
        assertThrows(IOException.class,()->assistant.validate("""
            {"message":"建议","sources":[{"name":"数据","url":"file:///data"}]}
            """));
    }

    @Test void validatesAggregationAndComparisonFunctions() throws IOException {
        var request="""
            {"message":"建议按合同取发货日期","steps":[
              {"name":"过滤","op":"filter","input":"账","field":"科目","fn":"in","arg":"1,2","constant":true},
              {"name":"标记","op":"if","input":"过滤","field":"类型","fn":"notIn","arg":"SA,AB","constant":true,"as":"保留","yes":"是","no":"否"},
              {"name":"合并","op":"group","input":"底稿","keys":["合同"],"metrics":[{"field":"日期","fn":"first","as":"日期"}]}]}
            """;
        assertEquals(3,assistant.validate(request).get("steps").size());
        assertThrows(IOException.class,()->assistant.validate(request.replace("notIn","unknown")));
        assertThrows(IOException.class,()->assistant.validate(request.replace("first","last")));
    }
}
