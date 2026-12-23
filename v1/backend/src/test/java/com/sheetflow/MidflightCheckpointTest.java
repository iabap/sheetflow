package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.FlowLayout;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MidflightCheckpointTest {
    @TempDir Path root;
    final ObjectMapper json=new ObjectMapper();
    final ObjectNode request=json.createObjectNode(),state=request.putObject("state");
    final List<JsonNode> calls=new ArrayList<>();
    AgentWorkspaceService.Workspace ws;
    static final String DIRECT="""
        {"version":1,"goal":"填入明细","scope":"single","process":"direct","rules":[],"questions":[]}
        """;
    static final String FILLS="""
        {"version":1,"outputs":[],"fills":[{"at":"P1!A2","from":"S1","column":"编号","mode":"rows"},
        {"at":"P1!B2","from":"S2","column":"金额","mode":"rows"}]}
        """;
    static final String SORT="""
        {"op":"sort","name":"排序","from":"S1","column":"编号","order":"asc"}
        """;
    static final String SECOND="""
        {"op":"sort","name":"明细","from":"排序","column":"金额","order":"numDesc"}
        """;
    static final String SPLIT="""
        {"version":1,"outputs":[{"sheet":"主表","from":"明细"},{"sheet":"附表","from":"S2"}],
        "split":{"from":"明细","by":"批号","keys":[]}}
        """;
    static final String NO_KEY="""
        {"version":1,"keys":{"S2":""}}
        """;
    static final String STEPS="""
        {"steps":[{"name":"排序","op":"sort","field":"金额","input":"@sf_source_1","fn":"asc"}]}
        """;
    void setup(boolean template,boolean edit)throws Exception{
        List<Source> sources=List.of(new Source("秘密主表","",1),new Source("秘密辅表","",1));
        var files=new ArrayList<List<AgentWorkspaceService.Stored>>();
        for(var csv:List.of("编号,金额,批号,备注\nX,20,A,隐私客户甲\nY,30,B,隐私客户乙\n","编号,金额\nA,15\nB,23\n")){
            var path=Files.writeString(root.resolve(files.size()+".csv"),csv);
            files.add(List.of(new AgentWorkspaceService.Stored("保密文件.csv",path)));
        }
        Path path=null;
        if(template){
            path=root.resolve("layout.xlsx");
            try(var book=new XSSFWorkbook();var out=Files.newOutputStream(path)){
                var sheet=book.createSheet("登记");
                var row=sheet.createRow(0);
                row.createCell(0).setCellValue("编号");
                row.createCell(1).setCellValue("金额");
                var target=sheet.createRow(1);
                target.createCell(0);target.createCell(1);
                book.write(out);
            }
            state.putArray("layout").addObject().put("sheet","登记").putObject("detailTargets").put("A2","编号").put("B2","金额");
        }
        var base=new Plan(sources,List.of(),List.of(new Output("结果","秘密主表",List.of())),"",edit?
                List.of(new FlowLayout.Binding("登记","B2","秘密主表","金额","count")):List.of());
        ws=new AgentWorkspaceService.Workspace("session","actor","A",base,files,path,null,null,0,Instant.now(),Instant.now());
        request.putArray("messages").addObject().put("role","user").put("content","处理明细");
        state.put("allowCheckpoints",true);
        if(!edit)state.put("imported",true).put("designVersion",1);
        else state.putObject("plan").putArray("bindings").addObject().put("sheet","登记").put("cell","B2");
    }
    AgentTools.Preparation prepared;
    JsonNode previousDesign;
    String lastEvents;
    JsonNode run(ModelClient client)throws Exception{
        var events=new StringBuilder();
        new FlowAssistant(json,client,"测试",new AgentTools(json,null)).stream(request,ws,new FlowAssistant.Sink(){
            public void write(String event){events.append(event);}
            public void remember(AgentTools.Preparation value){prepared=value;}
            public AgentTools.Preparation prepared(){return previousDesign==null?null:prepared;}
            public JsonNode previousDesign(){return previousDesign;}
        });
        lastEvents=events.toString();
        for(var line:events.toString().split("\n"))if(line.startsWith("data: ")){
            var value=json.readTree(line.substring(6)).at("/snapshot/proposal");
            if(value.isObject()){
                for(String secret:List.of("秘密主表","秘密辅表","隐私客户","保密文件.csv"))
                    assertFalse(value.path("checkpoint").toString().contains(secret),value::toString);
                return value;
            }
        }
        throw new AssertionError(events);
    }
    JsonNode design(String... responses)throws Exception{
        calls.clear();
        var queue=new ArrayDeque<>(List.of(responses));
        var result=run(new ModelClient(json){
            @Override String structured(Model model,List<Map<String,String>> messages,JsonNode schema)throws IOException{
                calls.add(json.readTree(messages.get(1).get("content")));
                assertFalse(queue.isEmpty(),messages.get(0).get("content"));
                return queue.removeFirst();
            }
        });
        assertTrue(queue.isEmpty(),result::toString);
        return result;
    }
    void answer(JsonNode card,String answer){
        state.put("forcePropose",true).set("checkpoint",card.get("checkpoint"));
        state.putObject("decisions").put("supplement","").putArray("items").addObject()
                .put("question",card.at("/questions/0/question").asText()).put("answer",answer);
        request.withArray("messages").addObject().put("role","user").put("content",answer);
    }
    void check(JsonNode card,String stage,int round){
        assertEquals("clarify",card.path("mode").asText(),card::toString);
        assertEquals("design",card.at("/checkpoint/engine").asText());
        assertEquals(round,card.at("/checkpoint/round").asInt());
        assertEquals(stage,card.at("/checkpoint/stage").asText());
        assertTrue(card.at("/design/stages").isArray());
        assertFalse(card.has("trialError"));
    }
    @Test void scopeAnswerUsesPreparedInputsAndSkipsAnotherIntentCall()throws Exception{
        setup(true,false);
        var card=design(DIRECT.replace("single","unknown"));
        assertEquals("q_scope",card.at("/questions/0/id").asText(),card::toString);
        previousDesign=card.get("design");
        assertNotNull(prepared);
        answer(card,"全部合并到一个 Excel 工作簿");
        var result=design(FILLS.replace("S2","S1"));
        assertEquals("propose",result.path("mode").asText(),result::toString);
        assertEquals(1,calls.size());
        assertTrue(lastEvents.contains("沿用上轮源表"));
        assertFalse(lastEvents.contains("profile_sources"));
    }
    @Test void mixedRowResumesDeliveryWithoutReinterpretingIntent()throws Exception{
        setup(true,false);
        var card=design(DIRECT,FILLS,"{\"version\":1,\"rows\":{\"P1!2\":\"\"}}");
        check(card,"delivery",1);
        assertTrue(card.at("/questions/0/question").asText().contains("登记」第 2 行"));
        assertEquals("S2",card.at("/questions/0/options/1").asText());
        answer(card,"S1");
        var result=design(FILLS.replace("S2","S1"));
        assertEquals(1,calls.size());
        assertEquals(json.readTree(FILLS),calls.get(0).path("previousDelivery"));
        assertEquals("propose",result.path("mode").asText(),result::toString);
        assertEquals("@sf_source_1",result.at("/bindings/1/input").asText());
    }
    @Test void missingColumnThenSplitRetainsVerifiedPrefixAndRecomputesRows()throws Exception{
        setup(false,false);
        String bad=SECOND.replace("金额","金额值");
        var first=design(DIRECT.replace("single","split").replace("direct","subset"),
                "{\"version\":1,\"steps\":["+SORT+","+bad+"]}","{\"version\":1,\"step\":"+bad+"}");
        check(first,"processing",1);
        assertEquals(1,first.at("/checkpoint/failedStepIndex").asInt());
        assertEquals(1,first.at("/design/stages").size());
        assertEquals("金额",first.at("/questions/0/options/0").asText());
        answer(first,"金额");
        var second=design("{\"version\":1,\"steps\":["+SORT+","+SECOND+"]}",SPLIT,NO_KEY);
        assertEquals(json.readTree(SORT),calls.get(0).at("/confirmedPrefix/0"));
        assertEquals(json.readTree(bad),calls.get(0).at("/previousProcessing/steps/1"));
        check(second,"delivery",2);
        assertEquals("编号",second.at("/questions/0/options/0").asText());
        assertTrue(second.at("/questions/0/question").asText().contains("批号"));
        answer(second,"编号");
        state.withObject("/checkpoint").putObject("tables").putObject("明细").put("rows",999).putArray("columns").add("伪造列");
        Files.writeString(ws.sources().get(0).get(0).path(),"Z,40,A,个人数据\n",StandardOpenOption.APPEND);
        var result=design(SPLIT.replace("[]","[{\"from\":\"S2\",\"by\":\"编号\"}]"));
        assertEquals(1,calls.size());
        assertEquals(3,calls.get(0).at("/tables/明细/rows").asInt());
        assertFalse(calls.get(0).toString().contains("伪造列"));
        assertEquals("propose",result.path("mode").asText(),result::toString);
        assertEquals("编号",result.at("/split/keys/@sf_source_2").asText());
    }
    @Test void missingDeliveryColumnResumesBeyondTenRounds()throws Exception{
        setup(true,false);
        var bad=FILLS.replace("S2","S1").replace("金额","金额值");
        var fix="{\"version\":1,\"fills\":["+json.readTree(bad).at("/fills/1")+"]}";
        var card=design(DIRECT,bad,fix);
        check(card,"delivery",1);
        assertEquals("金额",card.at("/questions/0/options/0").asText());
        assertTrue(card.at("/questions/0/options").toString().contains("跳过该位置"));
        answer(card,"金额");
        var result=design(FILLS.replace("S2","S1"));
        assertEquals("金额",result.at("/bindings/1/field").asText(),result::toString);
        for(int round=2;round<=12;round++){
            card=design(bad,fix);
            check(card,"delivery",round);
            answer(card,"金额");
        }
        assertEquals("金额",design(FILLS.replace("S2","S1")).at("/bindings/1/field").asText());
    }
    @Test void cancellingSplitChangesScopeWithoutRegeneratingSteps()throws Exception{
        setup(false,false);
        var split=SPLIT.replace("明细","S1");
        var card=design(DIRECT.replace("single","split"),split,NO_KEY);
        check(card,"delivery",1);
        answer(card,MidflightCheckpoint.SINGLE);
        var result=design("{\"version\":1,\"outputs\":"+json.readTree(split).get("outputs")+"}");
        assertEquals("single",calls.get(0).at("/intent/scope").asText());
        assertEquals("propose",result.path("mode").asText(),result::toString);
        assertFalse(result.hasNonNull("split"));
    }
    @Test void exhaustedEditOnlyCheckpointsStepsBeforeMissingField()throws Exception{
        setup(true,true);
        var patch=(ObjectNode)json.readTree(STEPS);
        patch.withArray("steps").addObject().put("name","错误排序").put("op","sort").put("field","缺少的列")
                .put("input","排序").put("fn","desc");
        var card=run(new ModelClient(json){
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> tools){
                return new ChatTurn("",List.of(new ToolCall("step","dry_run_steps",patch.toString())),false);
            }
        });
        assertEquals("clarify",card.path("mode").asText(),card::toString);
        assertEquals(json.readTree(STEPS),card.at("/checkpoint/edits"));
        assertEquals(1,card.path("questions").size());
        assertTrue(card.at("/questions/0/question").asText().contains("缺少的列"),card::toString);
        assertTrue(card.at("/questions/0/options").toString().contains("金额"));
    }
    @Test void numericFailureKeepsPreviousSortInsteadOfDroppingSteps()throws Exception{
        setup(false,false);
        var bad=SECOND.replace("金额","备注");
        var card=design(DIRECT.replace("direct","subset"),"{\"version\":1,\"steps\":["+SORT+","+bad+"]}",
                "{\"version\":1,\"step\":"+bad+"}");
        check(card,"processing",1);
        assertEquals(1,card.at("/design/stages").size());
        assertTrue(card.at("/questions/0/question").asText().contains("非数字"));
        assertFalse(card.has("fallback"));
    }
    @Test void emptyFilterPausesAtFilterAfterBacktracking()throws Exception{
        setup(false,false);
        String filter="""
            {"version":1,"steps":[{"op":"filter","name":"有效行","from":"S1","column":"编号","test":"eq","value":"999"}]}
            """;
        var card=design(DIRECT.replace("direct","subset"),filter,
                "{\"version\":1,\"outputs\":[{\"sheet\":\"清单\",\"from\":\"有效行\"}]}",filter);
        check(card,"processing",1);
        assertTrue(card.at("/questions/0/question").asText().contains("有效行」筛成 0 行"));
    }
    @Test void joinExpansionNeedsAnExplicitAnswer()throws Exception{
        setup(false,false);
        Files.writeString(ws.sources().get(1).get(0).path(),"X,2\nX,3\n",StandardOpenOption.APPEND);
        String program="""
            {"version":1,"steps":[{"op":"join","name":"关联","from":"S1","right":"S2","relation":"manyToMany",
                "on":[{"left":"编号","right":"编号"}]}]}
            """;
        String output="""
            {"version":1,"outputs":[{"sheet":"清单","from":"关联"}]}
            """;
        var card=design(DIRECT.replace("direct","reshape"),program,output);
        check(card,"processing",1);
        assertEquals(MidflightCheckpoint.JOIN,card.at("/questions/0/question").asText());
        answer(card,MidflightCheckpoint.ALLOW_JOIN);
        var result=design(program,output);
        assertEquals("propose",result.path("mode").asText(),result::toString);
        assertEquals(3,result.at("/design/stages/0/rows").asInt());
    }
    @Test void malformedRepliesDoNotBecomeCheckpoints()throws Exception{
        setup(false,false);
        var result=design(DIRECT,"not JSON");
        assertEquals("modelReply",result.path("failureKind").asText());
        assertFalse(result.has("checkpoint"));
    }
    @Test void dryRunCheckpointIsRecheckedBeforeResumingAnEdit()throws Exception{
        setup(true,true);
        var card=run(new ModelClient(json){
            int turn;
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> tools){
                if(turn++==0)return new ChatTurn("",List.of(new ToolCall("step","dry_run_steps",STEPS.replace("@sf_source_1","秘密主表"))),false);
                return new ChatTurn("""
                    {"mode":"clarify","message":"确认","questions":[{"question":"如何填写金额？","options":["合计","首行"]}]}
                    """,List.of(),false);
            }
        });
        assertEquals("orchestrator",card.at("/checkpoint/engine").asText(),card::toString);
        assertEquals(1,card.at("/checkpoint/round").asInt());
        assertEquals(json.readTree(STEPS),card.at("/checkpoint/edits"));
        answer(card,"合计");
        state.withObject("/checkpoint/edits").putArray("rows").add("伪造记录");
        var result=run(new ModelClient(json){
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> tools){
                assertTrue(messages.toString().contains("前序已试算通过的修改草稿"));
                assertTrue(messages.toString().contains("@sf_source_1"));
                assertFalse(messages.toString().contains("伪造记录"));
                return new ChatTurn("""
                    {"mode":"propose","message":"合计","steps":[{"name":"排序","op":"sort","field":"金额","input":"@sf_source_1","fn":"asc"}],
                    "bindings":[{"sheet":"登记","cell":"B2","input":"排序","field":"金额","mode":"sum"}]}
                    """,List.of(),false);
            }
        });
        assertEquals("propose",result.path("mode").asText(),result::toString);
        assertEquals("排序",result.at("/bindings/0/input").asText());
    }
}
