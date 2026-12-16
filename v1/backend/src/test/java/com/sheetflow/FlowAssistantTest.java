package com.sheetflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FlowAssistantTest {
    final FlowAssistant assistant=new FlowAssistant(new ObjectMapper(),"unused");

    @Test void clarificationDiscardsEvenIncompletePatches() throws IOException {
        var reply=assistant.validate("""
            {"mode":"clarify","message":"请确认","understood":[" 按客户拆分 "," ","保留原公式"],
             "questions":[{"id":"  ","question":" 哪些科目？ ","options":[" 应收 ","","预收"],"multi":true},
                          {"question":"同合同如何汇总？"}],
             "sources":[{}],"steps":[{"op":"group"}],"outputs":[{}],"bindings":[{}],"split":{"input":"待定"}}
            """);
        assertEquals("clarify",reply.path("mode").asText());
        assertEquals("按客户拆分",reply.at("/understood/0").asText());
        assertEquals(2,reply.path("understood").size());
        assertEquals("q1",reply.at("/questions/0/id").asText());
        assertEquals("哪些科目？",reply.at("/questions/0/question").asText());
        assertTrue(reply.at("/questions/0/multi").booleanValue());
        assertEquals("应收",reply.at("/questions/0/options/0").asText());
        assertEquals(2,reply.at("/questions/0/options").size());
        assertEquals("q2",reply.at("/questions/1/id").asText());
        assertFalse(reply.at("/questions/1/multi").asBoolean(true));
        assertFalse(reply.has("split"));
        for(var key:List.of("sources","steps","outputs","bindings"))
            assertTrue(reply.path(key).isArray()&&reply.get(key).isEmpty());
    }

    @Test void infersModesAndBoundsInteractiveFields() throws IOException {
        var mapper=new ObjectMapper();
        var raw=mapper.createObjectNode().put("message","请确认");
        var plain=assistant.validate(raw.toString());
        assertEquals("clarify",plain.path("mode").asText());
        assertTrue(plain.get("questions").isEmpty());
        var items=raw.putArray("understood");
        for(int i=0;i<21;i++)items.add("字".repeat(250));
        var questions=raw.putArray("questions");
        for(int i=0;i<7;i++){
            var options=questions.addObject().put("id","id".repeat(20)).put("question","问".repeat(241)).putArray("options");
            for(int n=0;n<7;n++)options.add("选".repeat(101));
        }
        var reply=assistant.validate(raw.toString());
        assertEquals("clarify",reply.path("mode").asText());
        assertEquals(20,reply.get("understood").size());
        assertEquals(240,reply.at("/understood/0").asText().length());
        assertEquals(4,reply.get("questions").size());
        assertEquals(32,reply.at("/questions/0/id").asText().length());
        assertNotEquals(reply.at("/questions/0/id"),reply.at("/questions/1/id"));
        assertEquals(240,reply.at("/questions/0/question").asText().length());
        assertEquals(6,reply.at("/questions/0/options").size());
        assertEquals(100,reply.at("/questions/0/options/0").asText().length());
        questions.removeAll().addObject().put("question"," ");
        assertThrows(IOException.class,()->assistant.validate(raw.toString()));
    }

    @Test void proposalSuppressesQuestions() throws IOException {
        var reply=assistant.validate("""
            {"mode":"propose","message":"建议拆分","questions":[{"question":"如何拆分？"}],
             "split":{"input":"订单","field":"客户编号"}}
            """);
        assertEquals("propose",reply.path("mode").asText());
        assertTrue(reply.get("questions").isEmpty());
        assertTrue(reply.get("understood").isEmpty());
        assertEquals("客户编号",reply.at("/split/field").asText());
    }

    private static class RecordingClient extends ModelClient {
        final List<Map<String,String>> sent=new ArrayList<>();
        RecordingClient(ObjectMapper mapper){super(mapper);}
        @Override String chat(Model model,List<Map<String,String>> messages,boolean test){
            sent.clear();
            sent.addAll(messages);
            return "{\"message\":\"收到\"}";
        }
    }

    @Test void evenExactDemoLayoutAndForcedRepliesUseOnlyUserContext() throws IOException {
        var mapper=new ObjectMapper();
        var client=new RecordingClient(mapper);
        var agent=new FlowAssistant(mapper,client,"test");
        var request=mapper.readTree("""
            {"messages":[{"role":"user","content":"请直接生成"}],"state":{"forcePropose":true,"plan":{"steps":[]},
             "fields":{"导入底稿":["SAP代码","客户名称","合同号","合同金额","收款合计","车间发货日期","应收账款余额","已开票金额"],
                       "FBL5N客户明细账":["客户","凭证日期","文本","总帐金额"]},
             "layout":[{"sheet":"询证函"},{"sheet":"设备报表","labels":{"A7":"合同号"}},{"sheet":"往来明细","labels":{"A7":"记账日期"}}]}}
            """);
        var state=request.withObject("/state");
        state.putObject("designExample").put("message","禁止传入的预制答案");
        state.putObject("confirmedPatch").put("message","禁止传入的预制答案");
        for(boolean force:List.of(true,false)){
            state.put("forcePropose",force);
            assertTrue(agent.run(request).contains("收到"));
            var prompt=client.sent.toString();
            for(String injected:List.of("禁止传入的预制答案","F10 和 F12","已发货合同","useExample","1122010020","有效底稿"))
                assertFalse(prompt.contains(injected),injected);
            assertTrue(prompt.contains("设备报表"));
            assertTrue(prompt.contains("FBL5N客户明细账"));
            assertEquals(force,prompt.contains("不要继续追问"));
        }
        var guide=client.sent.get(0).get("content");
        state.remove(List.of("layout","fields"));
        state.withObject("/plan").put("instructions","遵循自定义规则");
        agent.run(request);
        assertEquals(guide,client.sent.get(0).get("content"));
        assertTrue(client.sent.get(1).get("content").contains("遵循自定义规则"));
    }

    @Test void keepsEightTurnsAndConfirmedRulesEvenWhenHistoryOverflows() throws IOException {
        var mapper=new ObjectMapper();
        var client=new RecordingClient(mapper);
        var sent=client.sent;
        var agent=new FlowAssistant(mapper,client,"test");
        var request=mapper.createObjectNode();
        var state=request.putObject("state").put("forcePropose",true);
        state.putArray("confirmed").add("按客户拆分").add("开票取最大值");
        state.putObject("plan").put("instructions","字".repeat(19500));
        var history=request.putArray("messages");
        for(int i=1;i<=8;i++){
            history.addObject().put("role","user").put("content","要求"+i);
            history.addObject().put("role","assistant").put("content","追问"+i);
        }
        history.addObject().put("role","user").put("content","答".repeat(2500));
        agent.run(request);
        assertEquals(18,sent.size());
        assertEquals("要求1",sent.get(1).get("content"));
        assertEquals("追问8",sent.get(16).get("content"));
        String last=sent.get(17).get("content");
        assertTrue(last.contains("已确认口径：\n- 按客户拆分\n- 开票取最大值\n本次要求："+"答".repeat(2500)));
        assertTrue(last.contains("必须返回 mode=\"propose\""));
        history.insertObject(0).put("role","user").put("content","已超出窗口");
        agent.run(request);
        assertEquals(18,sent.size());
        assertEquals("要求1",sent.get(1).get("content"));
        history.insertObject(15).put("role","user").put("content","长".repeat(10001));
        state.put("forcePropose",false);
        agent.run(request);
        assertEquals(4,sent.size());
        assertEquals("要求8",sent.get(1).get("content"));
        assertTrue(sent.get(3).get("content").contains("开票取最大值"));
        assertFalse(sent.get(3).get("content").contains("不要继续追问"));
    }

    @Test void acceptsTypedSuggestionWithoutExecutingIt() throws IOException {
        var proposal=assistant.validate("""
            {"message":"按商品汇总","steps":[{"name":"合计","op":"group","input":"明细","keys":["商品"],
              "metrics":[{"field":"金额","fn":"sum","as":"总价"}]}]}
            """);
        assertEquals("propose",proposal.path("mode").asText());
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

    @Test void streamsBeforeCallingModelAndRepairsFromSchemaOnly()throws Exception{
        var mapper=new ObjectMapper();
        var chunks=new ArrayList<String>();
        var client=new RecordingClient(mapper){
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test){
                assertTrue(chunks.get(0).contains("RUN_STARTED"));
                assertTrue(chunks.get(1).contains("分析表头与版式"));
                assertTrue(chunks.get(2).contains("模型思考中"));
                sent.addAll(messages);
                return """
                    {"mode":"clarify","message":"建议更正","outputs":[{"sheet":"合计","input":"订单"}]}
                    """;
            }
        };
        var agent=new FlowAssistant(mapper,client,"test");
        var request=mapper.readTree("""
            {"messages":[{"role":"user","content":"私密信息"}],"state":{"confirmed":["按客户汇总"],
             "plan":{"instructions":"私密信息"},"layout":[{"labels":{"A1":"私密信息"}}],
             "repair":{"attempt":1,"error":"私密信息.xlsx · 找不到列「客户编码」，请核对表头，私密信息",
             "availableColumns":{"订\\n单":["客户编号","金额",{"value":"私密信息"}],"rows":["私密信息"]},
             "failedProposal":{"message":"私密信息","rows":[["私密信息"]],"steps":[{"name":"统计","op":"group",
             "input":"订单","keys":["客户编码"],"arg":"私密信息","metrics":[{"field":"金额","fn":"sum","rows":["私密信息"]}]}]}}}}
            """);
        agent.stream(request,chunks::add);
        var prompt=client.sent.get(1).get("content");
        for(var text:List.of("后台试算时失败","找不到列","客户编号","客户编码","订单","金额","propose"))assertTrue(prompt.contains(text),prompt);
        assertFalse(client.sent.toString().contains("私密信息"));
        assertTrue(chunks.get(3).contains("校验方案结构"));
        assertTrue(chunks.get(4).contains("\"mode\":\"propose\""));
        assertTrue(chunks.get(4).contains("按客户汇总"));
        assertTrue(chunks.get(4).contains("RUN_FINISHED"));
        assertEquals(2,client.sent.size());
        request.withObject("/state/repair").put("attempt",3);
        assertThrows(IOException.class,()->RepairPrompt.build(request.get("state")));
    }

    @Test void disconnectStopsWritesAndReleasesModelSlot()throws Exception{
        var mapper=new ObjectMapper();
        var client=new RecordingClient(mapper);
        var agent=new FlowAssistant(mapper,client,"test");
        var request=mapper.readTree("""
                {"messages":[{"role":"user","content":"汇总"}],"state":{}}
                """);
        var chunks=new ArrayList<String>();
        assertThrows(IOException.class,()->agent.stream(request,chunk->{
            chunks.add(chunk);
            if(chunk.contains("模型思考中"))throw new IOException("closed");
        }));
        assertEquals(3,chunks.size());
        assertTrue(client.sent.isEmpty());
        assertTrue(agent.run(request).contains("收到"));
    }

    @Test void guideSupportsPlainLanguageContractScopedSplitting() throws IOException {
        var mapper=new ObjectMapper();
        var client=new RecordingClient(mapper);
        var agent=new FlowAssistant(mapper,client,"test");
        var request=mapper.readTree("""
            {"messages":[{"role":"user","content":"按询证函编号分文件，第三页只留底稿里的合同"}],"state":{"plan":{"steps":[]}}}
            """);
        agent.run(request);
        String system=client.sent.get(0).get("content");
        assertFalse(system.contains("禁止为拆分而 join 两张明细"));
        assertFalse(system.contains("询证函"));
        assertTrue(system.contains("manyToOne"));
        assertFalse(system.contains("底稿"));
        assertTrue(client.sent.get(1).get("content").contains("第三页只留底稿里的合同"));
        var proposal=assistant.validate("""
            {"mode":"propose","message":"按询证函编号拆文件并只保留底稿合同流水","understood":["按询证函编号独立出函","明细仅保留底稿合同"],
             "steps":[
               {"name":"匹配底稿合同","op":"join","input":"剔除重分类","right":"合同汇总","fn":"manyToOne","keys":["客户","付款参考"],"match":["SAP代码","合同号"]},
               {"name":"底稿合同流水","op":"filter","input":"匹配底稿合同","field":"询证函编号","fn":"notEmpty","constant":true,"arg":""}
             ],
             "split":{"input":"计算未开票","field":"询证函编号","pattern":"{分组}_{客户名称}_询证函","keys":{}}}
            """);
        assertEquals("propose",proposal.path("mode").asText());
        assertEquals("manyToOne",proposal.at("/steps/0/fn").asText());
        assertEquals("询证函编号",proposal.at("/split/field").asText());
    }

    @Test void toleratesCloudModelNullArraysThinkTagsAndArrayInArgs() throws IOException {
        assertEquals("{\"ok\":true}",ModelClient.stripJson("<think>reasoning</think>\n```json\n{\"ok\":true}\n```"));
        var reply=assistant.validate("""
            {"mode":"propose","message":"已生成","sources":null,"split":{},
             "steps":[{"name":"筛科目","op":"filter","input":"FBL5N","field":"总账科目","fn":"in","constant":true,
                       "arg":["1122010020","2204010020"],"keys":null,"match":null,"metrics":null}],
             "outputs":[{"sheet":"结果","input":"筛科目","columns":null}],
             "bindings":[{"sheet":"询证函","cell":"$b$3","input":"筛科目","field":"客户","mode":"first"}]}
            """);
        assertEquals("propose",reply.path("mode").asText());
        assertFalse(reply.has("split"));
        assertEquals("1122010020,2204010020",reply.at("/steps/0/arg").asText());
        assertEquals("B3",reply.at("/bindings/0/cell").asText());
    }

    @Test void forwardsSanitizedCodeEnumsToPromptAndRepairWithoutLeakingPii() throws IOException {
        var mapper=new ObjectMapper();
        var client=new RecordingClient(mapper);
        var agent=new FlowAssistant(mapper,client,"test");
        var request=mapper.readTree("""
            {"messages":[{"role":"user","content":"按模板生成"}],"state":{"plan":{"steps":[]},
             "fieldEnums":{"FBL5N":{"总账科目":["1122010020","私密客户有限公司"],"凭证类型":["RV","SA","user@example.com"]},
                           "私密有限公司":{"总账科目":["1122010020"]}}}}
            """);
        agent.run(request);
        String msg=client.sent.get(1).get("content");
        assertTrue(msg.contains("\"1122010020\""));
        assertTrue(msg.contains("\"SA\""));
        assertFalse(msg.contains("私密客户有限公司"));
        assertFalse(msg.contains("user@example.com"));
        assertFalse(msg.contains("私密有限公司"));
        var repairReq=mapper.readTree("""
            {"messages":[{"role":"user","content":"修复"}],"state":{"plan":{"steps":[]},
             "fieldEnums":{"FBL5N":{"总账科目":["1122010020"]}},
             "repair":{"attempt":1,"error":"步骤「筛科目」将上游 1446 行全部筛为 0 行，请核对",
             "availableColumns":{"FBL5N":["总账科目","总帐金额"]},
             "failedProposal":{"steps":[{"name":"筛科目","op":"filter","input":"FBL5N","field":"总账科目","fn":"in"}]}}}}
            """);
        String repairPrompt=RepairPrompt.build(repairReq.get("state"));
        assertTrue(repairPrompt.contains("全部筛为 0 行"));
        assertTrue(repairPrompt.contains("1122010020"));
    }
}
