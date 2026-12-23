package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.FlowLayout;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static com.sheetflow.ReferenceComparatorTest.safe;
import static org.junit.jupiter.api.Assertions.*;

class AgentOrchestratorTest {
    @TempDir Path root;
    final ObjectMapper json=new ObjectMapper();
    final AgentTools tools=new AgentTools(json,null);
    static final String SORT="""
        {"steps":[{"name":"排序","op":"sort","field":"金额","input":"左","fn":"asc"}]}
        """;
    static final String WARN="""
        {"bindings":[{"sheet":"表","cell":"A2","input":"左","field":"金额","mode":"first"}]}
        """;
    static final String GOOD=WARN.replace("first","sum");
    static final String BAD=WARN.replace("金额","不存在");
    AgentWorkspaceService.Workspace ws;
    @BeforeEach void fixture()throws Exception{
        var base=new Plan(List.of(new Source("左","",1),new Source("仅本地右表","",1)),List.of(),
                List.of(new Output("结果","左",List.of())),null,List.of(new FlowLayout.Binding("表","A2","左","金额","count")));
        var files=new ArrayList<List<AgentWorkspaceService.Stored>>();
        for(var csv:List.of("""
                编号,金额,状态,客户,电话,备注,邮箱
                00HT-X773,58291.73,OK,隐私客户甲,13912345678,个人备注,secret@example.com
                Z888,23,OK,Alice,13912345678,Alice,secret@example.com
                Z888,21,NO,Alice,13912345678,Alice,secret@example.com
                ,31,NO,Alice,13912345678,Alice,secret@example.com
                ""","编号,金额\nHT-X773,12\nZ888,14\nZ888,15\n")){
            var file=Files.writeString(root.resolve(files.size()+".csv"),csv);
            files.add(List.of(new AgentWorkspaceService.Stored("秘密文件.csv",file)));
        }
        var layout=root.resolve("秘密文件.xlsx");
        try(var book=new XSSFWorkbook();var out=Files.newOutputStream(layout)){
            var sheet=book.createSheet("表");
            var row=sheet.createRow(0);
            row.createCell(0).setCellValue("金额");
            row.createCell(1).setCellValue("编号");
            var second=sheet.createRow(1);
            second.createCell(0);second.createCell(1);
            var bottom=sheet.createRow(2);
            bottom.createCell(0).setCellFormula("SUM(A2:A2)");
            bottom.createCell(1).setCellValue("隐私客户甲");
            sheet.addMergedRegion(org.apache.poi.ss.util.CellRangeAddress.valueOf("B3:C3"));
            book.write(out);
        }
        ws=new AgentWorkspaceService.Workspace("id","user","A",base,files,layout,null,null,0,Instant.now(),Instant.now());
    }
    static void privateOnly(String data){
        safe(data);
        for(var secret:List.of("Alice","Z888","仅本地右表","SUM(A2:A2)"))assertFalse(data.contains(secret),data);
    }
    @Test void aggregateOnlyToolsAndStageAliases()throws Exception{
        var session=tools.new Session(ws,json.readTree("""
                [{"sheet":"表","directives":{"A2":"fill","B2":"keep","C2":"个人备注"}}]
                """),false);
        var columns=session.execute("inspect_column_profile","{\"source\":1}");
        privateOnly(columns.toString());
        assertEquals(4,columns.path("totalRows").asInt(),columns.toString());
        assertEquals(1,columns.at("/columns/0/blankCount").asInt());
        assertEquals(2,columns.at("/columns/0/distinctCount").asInt());
        assertTrue(columns.at("/columns/0/hasLeadingZeros").asBoolean());
        assertEquals(2,columns.at("/columns/2/codeEnums").size());
        assertTrue(columns.at("/columns/3/codeEnums").isEmpty());
        var sheet=session.execute("inspect_template_sheet","{\"sheet\":\"表\"}");
        privateOnly(sheet.toString());
        assertEquals("A3",sheet.at("/formulaCells/0").asText(),sheet.toString());
        assertEquals("B3",sheet.at("/mergedRegions/0/cell").asText());
        assertEquals("金额",sheet.at("/labels/A1").asText());
        assertEquals(2,sheet.path("directives").size());
        assertFalse(sheet.path("detailTargets").toString().contains("B2"));
        var dry=session.execute("dry_run_steps",SORT);
        privateOnly(dry.toString());
        assertEquals(4,dry.at("/stages/2/rowCount").asInt(),dry.toString());
        assertNull(session.bestVerified);
        var keys=session.execute("inspect_key_relationship","""
                {"leftSource":"排序","leftKeys":["编号"],"rightSource":2,"rightKeys":["编号"]}
                """);
        privateOnly(keys.toString());
        assertEquals("manyToMany",keys.path("inferredRelation").asText(),keys.toString());
        assertEquals(1,keys.path("leftBlankKeys").asInt());
        assertEquals(2,keys.path("leftMatchedRows").asInt());
        assertEquals(50,keys.path("leftMatchRate").asDouble());
        assertEquals(2,keys.path("rightMatchedRows").asInt());
        assertEquals(1,keys.path("formatMismatchCount").asInt());
        var joined=session.execute("dry_run_steps","""
                {"steps":[{"op":"join","name":"关联","input":"左","right":"仅本地右表","keys":["编号"],"match":["编号"],"fn":"manyToMany"}]}
                """);
        privateOnly(joined.toString());
        assertTrue(joined.toString().contains("S2.金额"));
        assertEquals("JOIN_ROW_AMPLIFICATION",joined.at("/stages/2/warnings/0").asText());
        var bad=session.execute("dry_run_steps",SORT.replace("金额","个人备注"));
        privateOnly(bad.toString());
        assertEquals("FIELD_NOT_FOUND",bad.path("errorCode").asText());
        assertEquals(1,bad.path("failedStep").asInt());
        assertFalse(session.execute("dry_run_steps","{\"sources\":[],\"steps\":[]}").path("ok").asBoolean());
        session.onlyEdit=json.readTree("{\"type\":\"binding\",\"name\":\"表\",\"cell\":\"A2\"}");
        assertTrue(session.execute("dry_run_steps",SORT).path("protected").asBoolean());
    }
    abstract class Cloud extends ModelClient {
        int round;
        Cloud(){super(AgentOrchestratorTest.this.json);}
        @Override Model active(long id,String fallback){return new Model("OPENAI_COMPAT","","test",null);}
        @Override String chat(Model m,List<Map<String,String>> messages,boolean test)throws IOException{
            privateOnly(messages.toString());
            throw new IOException("no synthesis");
        }
        ChatTurn call(String name,String args){return new ChatTurn("",List.of(new ToolCall("id"+round,name,args)),false);}
    }
    JsonNode run(Cloud client)throws Exception{return run(client,false);}
    JsonNode run(Cloud client,boolean lock)throws Exception{
        var request=json.createObjectNode();
        request.putArray("messages").addObject().put("role","user").put("content","修改金额汇总");
        request.putObject("state").putObject("plan").set("bindings",json.valueToTree(ws.basePlan().bindings()));
        if(lock)request.withObject("/state").putArray("locks").addObject().put("type","binding").put("name","表").put("cell","A2");
        var events=new StringBuilder();
        new FlowAssistant(json,client,"test",tools).stream(request,ws,events::append);
        privateOnly(events.toString());
        for(var line:events.toString().split("\n"))if(line.startsWith("data: ")){
            var state=json.readTree(line.substring(6)).path("snapshot");
            if(state.has("proposal"))return state;
        }
        throw new AssertionError(events);
    }
    @Test void editingReflectsAndRollsBackARegressingAttempt()throws Exception{
        for(boolean regress:List.of(false,true)){
            var client=new Cloud(){
                @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                    privateOnly(messages.toString());
                    assertEquals(9,definitions.size());
                    return switch(++round){
                        case 1->call("dry_run_steps",SORT);
                        case 2->{assertTrue(messages.toString().contains("rowDeltaRatio"));yield call("test_plan",WARN);}
                        case 3->{
                            assertEquals(ThinkingMode.DEEP,m.thinking());
                            assertTrue(messages.get(messages.size()-1).toString().contains("reviewNotes"));
                            yield call("test_plan",regress?BAD:GOOD);
                        }
                        case 4,5->{assertTrue(regress);yield call("test_plan",BAD);}
                        default->throw new AssertionError();
                    };
                }
            };
            var state=run(client);
            assertEquals(regress?"first":"sum",state.at("/proposal/bindings/0/mode").asText(),state.toString());
            assertEquals("REFLECT",state.at("/trace/2/phase").asText());
            assertEquals(2,state.at("/trace/2/round").asInt());
            assertEquals(regress?5:3,client.round);
            if(regress){
                assertTrue(state.at("/proposal/fallback").asBoolean());
                assertTrue(state.at("/proposal/reviewNotes").toString().contains("此前试算通过"));
            }
        }
    }
    @Test void fallbackUsesBoundedJsonToolsAndNormalProposal()throws Exception{
        var client=new Cloud(){
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                return new ChatTurn("",List.of(),true);
            }
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test){
                privateOnly(messages.toString());
                assertTrue(messages.toString().contains("call_tool"));
                return switch(++round){
                    case 1->"{\"action\":\"call_tool\",\"tool\":\"profile_sources\"}";
                    case 2->"{\"action\":\"call_tool\",\"tool\":\"dry_run_steps\",\"arguments\":"+SORT+"}";
                    case 3->{assertTrue(messages.toString().contains("rowDeltaRatio"));yield GOOD;}
                    default->throw new AssertionError();
                };
            }
        };
        var state=run(client);
        assertEquals("sum",state.at("/proposal/bindings/0/mode").asText());
        assertEquals("profile_sources",state.at("/trace/0/tool").asText());
        assertEquals("dry_run_steps",state.at("/trace/1/tool").asText());
        assertEquals("test_plan",state.at("/trace/2/tool").asText());
    }
    @Test void equalNumericCountsAllowRepairAndIdenticalFailuresForceAStrategyChange()throws Exception{
        for(boolean repeat:List.of(false,true)){
            var client=new Cloud(){
                @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> definitions)throws IOException{
                    privateOnly(messages.toString());
                    if(++round==1)return call("test_plan",GOOD.replace("金额","客户"));
                    if(repeat&&round==3){
                        assertTrue(messages.get(messages.size()-1).toString().contains("必须切换策略"));
                        return call("test_plan",GOOD);
                    }
                    var feedback=json.readTree(messages.get(messages.size()-1).get("content").toString());
                    assertEquals("INVALID_NUMBER",feedback.path("errorCode").asText());
                    assertEquals(0,feedback.path("failedBinding").asInt(-1));
                    assertEquals(round==2?"客户":"备注",feedback.at("/numberIssue/field").asText());
                    assertEquals(4,feedback.at("/numberIssue/nonNumericRows").asInt());
                    assertTrue(feedback.path("error").asText().contains("4 行"));
                    if(round==2)return call("test_plan",GOOD.replace("金额",repeat?"客户":"备注"));
                    assertFalse(repeat);
                    assertEquals(3,round);
                    return call("test_plan",GOOD);
                }
            };
            var state=run(client);
            assertEquals(repeat?2:3,state.path("trace").size(),state.toString());
            assertEquals(3,client.round);
            assertFalse(state.at("/proposal/fallback").asBoolean());
            assertEquals("金额",state.at("/proposal/bindings/0/field").asText());
        }
    }
    @Test void canonicalDuplicatesAreNotExecutedAgain()throws Exception{
        var client=new Cloud(){
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                return switch(++round){
                    case 1->call("inspect_column_profile","{\"source\":1,\"columns\":[\"金额\"]}");
                    case 2->call("inspect_column_profile","{\"columns\":[\"金额\"], \"source\":1}");
                    case 3->{assertTrue(messages.toString().contains("DUPLICATE_CALL"));yield call("test_plan",BAD);}
                    case 4,5->call("test_plan",BAD);
                    default->throw new AssertionError();
                };
            }
        };
        var state=run(client);
        assertEquals(5,client.round);
        assertEquals(3,state.path("trace").size(),state.toString());
        assertEquals("done",state.at("/trace/2/status").asText());
        var result=state.path("proposal");
        assertTrue(result.path("fallback").asBoolean());
        assertTrue(result.path("reviewNotes").toString().contains("A2"));
        assertEquals("count",result.at("/bindings/0/mode").asText());
        assertTrue(tools.new Session(ws).execute("test_plan",result.toString()).path("ok").asBoolean());
    }
    @Test void repeatedBadSumKeepsOnlyTheRunnableBindings()throws Exception{
        var patch=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(GOOD);
        patch.withArray("/bindings").addObject().put("sheet","表").put("cell","B2").put("input","左").put("field","备注").put("mode","sum");
        var client=new Cloud(){
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                round++;
                return call("test_plan",patch.toString());
            }
        };
        var state=run(client);
        assertEquals(3,client.round);
        var result=state.path("proposal");
        assertTrue(result.path("fallback").asBoolean(),state.toString());
        assertTrue(result.path("reviewNotes").toString().contains("B2"));
        assertEquals(1,result.path("bindings").size());
        assertEquals("sum",result.at("/bindings/0/mode").asText());
        assertTrue(tools.new Session(ws).execute("test_plan",result.toString()).path("ok").asBoolean());
    }
    @Test void failingIndependentStepIsRemovedAndRemainingPatchIsRetested()throws Exception{
        var patch=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(GOOD);
        patch.putArray("steps").addObject().put("op","calc").put("input","左").put("name","比值")
                .put("field","金额").put("fn","div").put("arg","0").put("constant",true).put("as","比值");
        var client=new Cloud(){
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                round++;
                return call("test_plan",patch.toString());
            }
        };
        var state=run(client);
        var result=state.path("proposal");
        assertTrue(result.path("fallback").asBoolean(),state.toString());
        assertTrue(result.path("steps").isEmpty());
        assertEquals("sum",result.at("/bindings/0/mode").asText());
        assertTrue(result.path("reviewNotes").toString().contains("第 1 步"));
        assertTrue(result.path("reviewNotes").toString().contains("除数为零"));
        assertTrue(tools.new Session(ws).execute("test_plan",result.toString()).path("ok").asBoolean());
    }
    @Test void unconfirmedManyToManyCannotRepairARightKeyConflict()throws Exception{
        var session=tools.new Session(ws);
        String join="""
                {"steps":[{"op":"join","name":"关联","input":"左","right":"仅本地右表","keys":["编号"],"match":["编号"],"fn":"manyToOne"}]}
                """;
        var failed=session.execute("test_plan",join);
        assertEquals("JOIN_RIGHT_DUPLICATE",failed.path("errorCode").asText());
        var expanded=session.execute("test_plan",join.replace("manyToOne","manyToMany"));
        privateOnly(expanded.toString());
        assertEquals("JOIN_CONFIRMATION",expanded.path("errorCode").asText(),expanded.toString());
        assertNull(session.bestVerified);
    }
    @Test void twoFormatCorrectionsCanStillReachATestedProposal()throws Exception{
        var client=new Cloud(){
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                round++;
                return new ChatTurn("隐私客户甲",List.of(),false);
            }
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test){
                privateOnly(messages.toString());
                return ++round==2?"not JSON":GOOD;
            }
        };
        var result=run(client);
        assertEquals(3,client.round);
        assertEquals("sum",result.at("/proposal/bindings/0/mode").asText());
        assertEquals("done",result.at("/trace/0/status").asText());
    }
    @Test void protectionEndsTheLoopWithoutAnAlternative()throws Exception{
        var client=new Cloud(){
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                round++;
                return call("test_plan",GOOD);
            }
        };
        var state=run(client,true);
        assertEquals(1,client.round);
        assertEquals("LOCKED_RULE",state.at("/proposal/errorCode").asText(),state.toString());
        assertFalse(state.path("proposal").has("bindings"));
        assertEquals(1,state.path("trace").size());
    }
    @Test void limitsParallelCallsAndPairsEveryResult()throws Exception{
        var client=new Cloud(){
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                if(++round==1){
                    var calls=new ArrayList<ToolCall>();
                    for(String field:List.of("编号","金额","状态","客户","电话","备注","邮箱"))
                        calls.add(new ToolCall("id"+calls.size(),"inspect_column_profile",
                                "{\"source\":1,\"columns\":[\""+field+"\"]}"));
                    return new ChatTurn("",calls,false);
                }
                assertEquals(2,round);
                privateOnly(messages.toString());
                assertEquals(6,messages.stream().filter(item->"tool".equals(item.get("role"))).count());
                for(int i=0;i<6;i++)assertEquals("id"+i,messages.get(messages.size()-6+i).get("tool_call_id"));
                return new ChatTurn(GOOD,List.of(),false);
            }
        };
        assertEquals(7,run(client).path("trace").size());
    }
    @Test void successfulButWorseTrialCannotReplaceTheCheckpoint()throws Exception{
        var session=tools.new Session(ws);
        assertTrue(session.execute("test_plan",GOOD).path("ok").asBoolean());
        var best=session.bestVerified;
        assertTrue(session.execute("test_plan",WARN).path("ok").asBoolean());
        assertFalse(session.qualityFindings().isEmpty());
        assertSame(best,session.bestVerified);
    }
    @Test void cloudNegotiatesOptionsAndIgnoresReasoning()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var sent=new CopyOnWriteArrayList<JsonNode>();
        server.createContext("/",exchange->{
            var body=json.readTree(exchange.getRequestBody());
            sent.add(body);
            var msg=json.createObjectNode().put("reasoning_content","{broken").put("content","{\"ok\":true}");
            var calls=msg.putArray("tool_calls");
            for(int n=1;n<=2;n++){
                var fn=calls.addObject().put("id","repeat").putObject("function").put("name","inspect_column_profile");
                var arg=json.createObjectNode().put("source",n);
                if(n==1)fn.put("arguments",arg.toString());else fn.set("arguments",arg);
            }
            String reject=body.has("tool_choice")?"tool_choice":body.has("enable_thinking")?"enable_thinking":"";
            var bytes=json.writeValueAsBytes(reject.isEmpty()?Map.of("choices",List.of(Map.of("message",msg))):Map.of("error",reject));
            exchange.sendResponseHeaders(reject.isEmpty()?200:400,bytes.length);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });
        server.start();
        try{
            var model=new ModelClient.Model("OPENAI_COMPAT","http://127.0.0.1:"+server.getAddress().getPort(),"cloud",null)
                    .thinking(ModelClient.ThinkingMode.DEEP);
            var turn=new ModelClient(json,null,null,new UrlSafety(true)).chatWithTools(model,List.of(),tools.toolDefinitions());
            assertEquals(3,sent.size());
            assertEquals("auto",sent.get(0).path("tool_choice").asText());
            assertTrue(sent.get(0).path("enable_thinking").asBoolean());
            assertEquals(32768,sent.get(0).path("max_tokens").asInt());
            assertEquals("{\"ok\":true}",turn.content());
            assertEquals(2,turn.toolCalls().size());
            assertNotEquals(turn.toolCalls().get(0).id(),turn.toolCalls().get(1).id());
            assertEquals("{\"source\":2}",turn.toolCalls().get(1).arguments());
        }finally{server.stop(0);}
    }
    @Test void cloud422ThinkingFallbackAndTruncatedReasoningContent()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            var body=json.readTree(exchange.getRequestBody());
            if(body.has("enable_thinking")){
                var bytes=json.writeValueAsBytes(Map.of("error","enable_thinking unsupported"));
                exchange.sendResponseHeaders(422,bytes.length);
                try(var stream=exchange.getResponseBody()){stream.write(bytes);}
                return;
            }
            var msg=json.createObjectNode().put("reasoning_content","long thoughts").put("content","");
            var choice=Map.of("finish_reason","length","message",msg);
            var bytes=json.writeValueAsBytes(Map.of("choices",List.of(choice)));
            exchange.sendResponseHeaders(200,bytes.length);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });
        server.start();
        try{
            var model=new ModelClient.Model("OPENAI_COMPAT","http://127.0.0.1:"+server.getAddress().getPort(),"cloud",null)
                    .thinking(ModelClient.ThinkingMode.DEEP);
            var client=new ModelClient(json,null,null,new UrlSafety(true));
            var err=assertThrows(IOException.class,()->client.chatWithTools(model,List.of(),tools.toolDefinitions()));
            assertEquals("truncated",err.getMessage());
        }finally{server.stop(0);}
    }
    @Test void longestUndisclosedSourcePrefixReplacesBeforeSuffixMatch()throws Exception{
        var base=new Plan(List.of(new Source("表","",1),new Source("左表","",1)),List.of(),
                List.of(new Output("结果","左表",List.of())),null,List.of());
        var files=new ArrayList<List<AgentWorkspaceService.Stored>>();
        for(int i=0;i<2;i++){
            var file=Files.writeString(root.resolve("suffix_"+i+".csv"),"编号,金额\nA,"+(i+1)+"\n");
            files.add(List.of(new AgentWorkspaceService.Stored(i+".csv",file)));
        }
        var localWs=new AgentWorkspaceService.Workspace("id2","user","A",base,files,null,null,null,0,Instant.now(),Instant.now());
        var session=tools.new Session(localWs);
        var joined=session.execute("dry_run_steps","""
                {"steps":[{"op":"join","name":"关联","input":"表","right":"左表","keys":["编号"],"match":["编号"],"fn":"oneToOne"}]}
                """);
        assertFalse(joined.toString().contains("左表"),joined.toString());
        assertFalse(joined.toString().contains("左S1."),joined.toString());
        assertTrue(joined.toString().contains("S2.金额"),joined.toString());
    }
}
