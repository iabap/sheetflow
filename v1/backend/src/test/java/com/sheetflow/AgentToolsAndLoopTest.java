package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.sheetflow.excel.FlowEngine.*;
import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.sheetflow.ReferenceComparatorTest.*;

class AgentToolsAndLoopTest {
    @TempDir Path root;
    final ObjectMapper json=new ObjectMapper();
    final SecurityConfig.SubjectAccess access=mock(SecurityConfig.SubjectAccess.class);
    final AgentTools tools=new AgentTools(json,null);
    final UsernamePasswordAuthenticationToken actor=new UsernamePasswordAuthenticationToken("owner",null);
    AgentWorkspaceService service;
    @BeforeEach void init()throws IOException{
        when(access.username(actor)).thenReturn("owner");
        service=new AgentWorkspaceService(access,root.toString());
        service.init();
    }
    AgentWorkspaceService.Workspace create()throws IOException{
        var plan=new Plan(List.of(new Source("源","",1)),List.of(),List.of(new Output("输出","源",List.of())),null,List.of());
        var csv="客户名称,合同号,金额,电话,备注,邮箱\n隐私客户甲,HT-X773,58291.73,13912345678,个人备注,secret@example.com";
        return service.create(actor,"A",plan,List.of(List.of(new Upload("秘密文件.csv",csv.getBytes()))),book(-1,4,false),"秘密文件.xlsx",book(1,4,true));
    }
    @Test void pythonProbeProjectsMaskedDataAndChecksOnlyNumbers()throws Exception{
        var ws=create();
        var file=Files.createTempFile(Path.of("/tmp"),"sf-probe",".sock");
        Files.delete(file);
        try(var listener=java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)){
            listener.bind(java.net.UnixDomainSocketAddress.of(file));
            var captured=java.util.concurrent.CompletableFuture.supplyAsync(()->{
                try(var peer=listener.accept()){
                    byte[] data=java.nio.channels.Channels.newInputStream(peer).readAllBytes();
                    java.nio.channels.Channels.newOutputStream(peer).write("{\"value\":\"58291.73\",\"other\":\"ignored\"}".getBytes());
                    return json.readTree(data);
                }catch(IOException e){throw new UncheckedIOException(e);}
            });
            var spec=json.createObjectNode().put("sheet",1).put("cell","E9").put("rule","按金额合计")
                    .put("code","result=sum(Decimal(x) for x in S1['金额'])");
            var probe=PythonAnalysis.evaluate(json,ws,new ModelMask(List.of("隐私客户甲","HT-X773","个人备注","13912345678","secret@example.com")),spec,file.toString());
            var data=captured.get(2,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(data.at("/tables/S1/rows/0/0").asText().startsWith("SF_"));
            assertFalse(data.toString().contains("秘密文件"));
            assertFalse(probe.evidence().has("other"));
            assertEquals("一致",probe.evidence().path("历史成品").asText());
            var session=tools.new Session(ws);
            session.pythonCheck=probe.check();
            assertEquals("一致",session.execute("test_plan",patch("E9")).path("pythonComparison").asText());
            assertFalse(session.bestVerified.patch().toString().contains("Decimal"));
            session.pythonCheck=new PythonAnalysis.Check(1,"E9",java.math.BigDecimal.ZERO);
            assertEquals("差异",session.execute("test_plan",patch("E9")).path("pythonComparison").asText());
        }finally{Files.deleteIfExists(file);}
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="SHEETFLOW_TEST_ANALYSIS",matches="true")
    void liveSandboxRepairsScriptAndHandsOnlyEvidenceToPlanner()throws Exception{
        assertTrue(PythonAnalysis.enabled());
        var client=new ModelClient(json){
            int attempts;
            @Override Model active(long id,String fallback){
                return new Model("OLLAMA","http://localhost",fallback,null,new ModelMask(List.of("隐私客户甲")),ThinkingMode.DEFAULT,true);
            }
            @Override String structured(Model m,List<Map<String,String>> messages,JsonNode schema){
                if(++attempts==2)assertTrue(messages.toString().contains("KeyError"));
                return json.createObjectNode().put("sheet",1).put("cell","E9").put("rule","按金额合计")
                        .put("code",attempts==1?"result=S1['未知列'].sum()":"result=sum(Decimal(x) for x in S1['金额'])").toString();
            }
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> tools){
                String prompt=messages.toString();
                assertTrue(prompt.contains("pythonAnalysis")&&prompt.contains("58291.73"));
                assertFalse(prompt.contains("Decimal("));
                return new ChatTurn(patch("E9"),List.of(),false);
            }
        };
        var events=new StringBuilder();
        new FlowAssistant(json,client,"test",tools).stream(json.readTree("""
                {"state":{"pythonAnalysis":true},"messages":[{"role":"user","content":"核对金额合计"}]}
                """),create(),events::append);
        assertEquals(2,client.attempts,events.toString());
        assertTrue(events.toString().contains("Python 独立核算一致"),events.toString());
        assertFalse(events.toString().contains("Decimal("));
    }
    @Test void isolationAndExpiry()throws Exception{
        var ws=create();
        var other=new UsernamePasswordAuthenticationToken("other",null);
        assertThrows(AccessDeniedException.class,()->service.get(other,"A",ws.id()));
        assertThrows(AccessDeniedException.class,()->service.get(actor,"B",ws.id()));
        assertThrows(AccessDeniedException.class,()->service.remove(other,ws.id()));
        assertThrows(AccessDeniedException.class,()->service.remove(actor,"../../"));
        service.get(actor,"A",ws.id());
        service.remove(actor,ws.id());
        verify(access).requirePublisher(actor,"A");
        assertFalse(Files.exists(ws.layout()));
        var first=create();
        create();create();var last=create();
        assertFalse(Files.exists(first.layout()));
        service.expire(Instant.now().plusSeconds(1801));
        assertFalse(Files.exists(last.layout()));
        assertThrows(AccessDeniedException.class,()->service.get(actor,"A",last.id()));
    }
    static String patch(String cell){
        return """
                {"mode":"propose","message":"已核验","bindings":[
                {"sheet":"往来明细","cell":"F2","input":"源","field":"客户名称","mode":"first"},
                {"sheet":"往来明细","cell":"A8","input":"源","field":"合同号","mode":"rows"},
                {"sheet":"往来明细","cell":"E8","input":"源","field":"金额","mode":"rows"},
                {"sheet":"往来明细","cell":"%s","input":"源","field":"金额","mode":"sum"}]}
                """.formatted(cell);
    }
    static final String bad="""
            {"steps":[{"name":"筛选","input":"源","op":"filter","constant":true,"fn":"eq","field":"合同号","arg":"NONE"}],
             "bindings":[{"sheet":"往来明细","cell":"A8","input":"筛选","field":"合同号","mode":"rows"}]}
            """;
    String run(ModelClient client)throws Exception{
        var events=new StringBuilder();
        new FlowAssistant(json,client,"test",tools).stream(json.readTree("""
                {"state":{},"messages":[{"role":"user","content":"请核验"}]}
                """),create(),events::append);
        safe(events.toString());
        return events.toString();
    }
    @Test void legacyChoicesCannotSupplyResultsOrBypassTheModelAndTrial()throws Exception{
        for(boolean valid:List.of(true,false)){
            var req=json.createObjectNode();
            req.putArray("messages").addObject().put("role","user").put("content","请按当前文件生成");
            var state=req.putObject("state").put("imported",true).put("autoDesign",true).put("forcePropose",true);
            state.set("confirmedPatch",json.readTree(patch("E9").replace("已核验","旧方案")));
            state.set("designExample",json.readTree(patch("C9").replace("已核验","旧方案")));
            state.putObject("designAnswers").put("scope","旧方案");
            var client=new ModelClient(json){
                int calls;
                @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> tools){
                    calls++;
                    String input=messages.toString();
                    safe(input);
                    assertFalse(input.contains("旧方案")||input.contains("useExample"));
                    assertTrue(input.contains("sourceFacts")&&input.contains("请按当前文件生成"));
                    return new ChatTurn(valid?patch("E9").replace("已核验","模型给出的方案"):bad,List.of(),false);
                }
            };
            var events=new StringBuilder();
            new FlowAssistant(json,client,"chosen-model",tools).stream(req,create(),events::append);
            String output=events.toString();
            safe(output);
            assertTrue(client.calls>=1);
            assertFalse(output.contains("旧方案"));
            assertEquals(valid,output.contains("比对一致"),output);
            assertEquals(valid,output.contains("模型给出的方案"),output);
            assertEquals(valid,output.contains("chosen-model"),output);
            assertEquals(!valid,output.contains("草稿未修改"),output);
        }
    }
    @Test void emptyDetailAndIncompleteTrialNeverCountAsSuccess()throws Exception{
        var session=tools.new Session(create());
        var patch=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(patch("E9"));
        patch.putArray("steps").addObject().put("name","空表").put("op","filter").put("input","源")
            .put("fn","empty").put("field","合同号").put("constant",true).put("arg","");
        for(var b:patch.path("bindings"))if("rows".equals(b.path("mode").asText()))
            ((com.fasterxml.jackson.databind.node.ObjectNode)b).put("input","空表");
        var empty=session.execute("test_plan",patch.toString());
        assertFalse(empty.path("ok").asBoolean(),empty.toString());
        assertTrue(empty.path("error").asText().contains("0 行"),empty.toString());
        assertNull(session.bestVerified);
        var hints=json.readTree("""
            [{"sheet":"函面","valueTargets":{"B3":"致"}},{"sheet":"往来明细","detailTargets":{"A8":"合同号"}}]
            """);
        session=tools.new Session(create(),hints,true);
        var missing=session.execute("test_plan",patch("E9"));
        assertFalse(missing.path("ok").asBoolean(),missing.toString());
        assertTrue(missing.path("error").asText().contains("第 1 张表"),missing.toString());
        assertNull(session.bestVerified);
    }
    @Test void errorGivesLocationWithoutEchoingInvalidField()throws Exception{
        var session=tools.new Session(create());
        var result=session.execute("test_plan",patch("E9").replace("合同号","隐私客户甲"));
        safe(result.toString());
        assertTrue(result.path("error").asText().contains("bindings[1].field"),result.toString());
        var missingAfterProjection=session.execute("test_plan","""
            {"steps":[{"name":"有效","input":"源","op":"filter","field":"合同号","fn":"notEmpty"},
                      {"name":"选列","input":"有效","op":"select","metrics":[{"field":"金额"}]},
                      {"name":"排序","input":"选列","op":"sort","field":"合同号","fn":"asc"}]}
            """);
        assertTrue(missingAfterProjection.path("error").asText().contains("steps[2].field"),missingAfterProjection.toString());
    }
    @Test void followUpFormulaUsesResolvedColumnsAndLeavesQuotedBracketsAlone()throws Exception{
        var session=tools.new Session(create());
        var request=json.readTree(patch("E9"));
        var steps=((com.fasterxml.jackson.databind.node.ObjectNode)request).putArray("steps");
        steps.addObject().put("name","计算").put("input","源").put("op","formula").put("as","合计")
                .put("arg","=[源.金 额]*2");
        steps.addObject().put("name","标识").put("input","计算").put("op","formula").put("as","标志")
                .put("arg","IF([合 计]>0,\"[金额]\",\"[未知]\")");
        var result=session.execute("test_plan",request.toString());
        assertTrue(result.path("ok").asBoolean(),result.toString());
        assertTrue(result.path("alignedReferences").asBoolean());
        var checked=session.bestVerified.patch();
        assertEquals("=[金额]*2",checked.at("/steps/0/arg").asText());
        assertEquals("IF([合计]>0,\"[金额]\",\"[未知]\")",checked.at("/steps/1/arg").asText());
        assertTrue(session.verified(checked));
        assertFalse(session.verified(request));
    }
    @Test void missingFormulaNamesOnlyKnownColumnsAndSkipsTheSameFailedPrefix()throws Exception{
        var session=tools.new Session(create());
        var request=json.readTree(patch("E9"));
        var steps=((com.fasterxml.jackson.databind.node.ObjectNode)request).putArray("steps");
        steps.addObject().put("name","秘密文件").put("input","源").put("op","select")
                .putArray("metrics").addObject().put("field","金额");
        var formula=steps.addObject().put("name","计算").put("input","秘密文件").put("op","formula")
                .put("as","合计").put("arg","[金额]+[合同号]");
        var failed=session.execute("test_plan",request.toString());
        safe(failed.toString());
        assertEquals("FORMULA_MISSING_COLUMN",failed.path("errorCode").asText(),failed.toString());
        var error=failed.path("error").asText();
        assertTrue(error.contains("第 2 步")&&error.contains("合同号")&&error.contains("第 1 步")&&error.contains("金额"),error);
        assertNull(session.bestVerified);
        var repeat=session.execute("test_plan",request.toString().replace("E9","C9"));
        assertTrue(repeat.path("repeatedFailure").asBoolean());
        assertEquals(error,session.lastError);
        formula.put("arg","IF([金额]>0,\"[个人备注]\",[隐私客户甲])");
        var unknown=session.execute("test_plan",request.toString());
        safe(unknown.toString());
        assertTrue(unknown.path("error").asText().contains("第 2 个列引用"),unknown.toString());
        formula.put("arg","[金额]*2");
        var corrected=session.execute("test_plan",request.toString());
        assertTrue(corrected.path("ok").asBoolean(),corrected.toString());
        assertTrue(session.verified(session.bestVerified.patch()));
    }
    @Test void unavailableModelOrOldSelectionMessageCannotReturnAnExample()throws Exception{
        for(boolean offline:List.of(false,true)){
            var req=json.readTree("""
                {"state":{"imported":true},"messages":[{"role":"user","content":"按要求生成"}]}
                """);
            req.withObject("/state").set("designExample",json.readTree(patch("E9")));
            var client=new ModelClient(json){
                int calls;
                @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> tools)throws IOException{
                    calls++;
                    assertFalse(messages.toString().contains("useExample"));
                    if(offline)throw new java.net.ConnectException();
                    return new ChatTurn("{\"mode\":\"useExample\"}",List.of(),false);
                }
                @Override String chat(Model m,List<Map<String,String>> messages,boolean test){
                    calls++;
                    return "{\"mode\":\"useExample\"}";
                }
            };
            var events=new StringBuilder();
            new FlowAssistant(json,client,"test",tools).stream(req,create(),events::append);
            String result=events.toString();
            safe(result);
            assertEquals(offline?1:3,client.calls);
            assertFalse(result.contains("generatedBy")||result.contains("比对一致")||result.contains("test_plan"),result);
            assertTrue(result.contains("草稿未修改")||result.contains("未能取得有效建议"),result);
        }
    }
    @Test void multiTurn()throws Exception{
        var client=new ModelClient(json){
            int turn;
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test){return patch("E9");}
            ChatTurn call(String name,String args){return new ChatTurn("",List.of(new ToolCall("id"+turn,name,args)),false);}
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                assertEquals(9,definitions.size());
                var last=messages.get(messages.size()-1).get("content").toString();
                safe(last);
                return switch(++turn){
                    case 1->call("profile_sources","{}");
                    case 2->{assertTrue(last.contains("distinctCount"),last);yield call("inspect_layout_and_reference","{}");}
                    case 3->{assertTrue(last.contains("totalColumns"),last);yield call("test_plan",bad);}
                    case 4->{assertTrue(last.contains("EMPTY_FILTER_0_ROWS"),last);yield call("test_plan",patch("C9"));}
                    case 5->{assertTrue(last.contains("layoutFilled"),last);yield call("compare_reference","{}");}
                    case 6->{assertTrue(last.contains("COLUMN_SHIFT"),last);yield call("test_plan",patch("E9"));}
                    default->new ChatTurn(patch("E9"),List.of(),false);
                };
            }
        };
        String events=run(client);
        assertTrue(events.contains("STATE_SNAPSHOT"));
        assertTrue(events.contains("\"trace\""));
        assertTrue(events.contains("\"status\":\"running\""));
        assertTrue(events.contains("\"mode\":\"propose\""),events);
        assertTrue(events.contains("比对一致"),events);
    }
    @Test void autoTestAndRepair()throws Exception{
        var client=new ModelClient(json){
            int turn;
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test)throws IOException{
                throw new IOException("simulated synthesis failure");
            }
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                return new ChatTurn(patch(++turn==1?"C9":"E9"),List.of(),false);
            }
        };
        assertTrue(run(client).contains("比对一致"));assertEquals(2,client.turn);
    }
    @Test void keepsVerifiedProposalWhenOnlyReferenceDiffRemains()throws Exception{
        var client=new ModelClient(json){
            int turn;
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test)throws IOException{
                throw new IOException("simulated synthesis failure");
            }
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                turn++;
                return new ChatTurn(patch("C9"),List.of(),false);
            }
        };
        String events=run(client);
        assertEquals(2,client.turn);
        assertTrue(events.contains("\"mode\":\"propose\""),events);
    }
    @Test void profilesAccountCodeEnumsSafely()throws Exception{
        var plan=new Plan(List.of(new Source("流水","",1)),List.of(),List.of(),null,null);
        var csv="客户,总账科目,凭证类型,金额\n隐私客户甲,1122010020,RV,100\n隐私客户乙,1122010020,DZ,200\n隐私客户丙,1122010020,RV,300\n";
        var profile=json.valueToTree(com.sheetflow.excel.SourceProfiler.profile(plan,List.of(List.of(new Upload("秘密.csv",csv.getBytes())))));
        safe(profile.toString());
        assertEquals("1122010020",profile.at("/sources/0/columns/1/enums/0").asText());
        assertTrue(profile.at("/sources/0/columns/0/enums").isMissingNode());
    }
    @Test void returnsLastVerifiedPatchWhenToolRoundsExhaustedAfterPassingTrial()throws Exception{
        var client=new ModelClient(json){
            int turn;
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test)throws IOException{
                throw new IOException("simulated synthesis failure");
            }
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                turn++;
                if(turn<=9)return new ChatTurn("",List.of(new ToolCall("c"+turn,"dry_run_steps",
                        "{\"steps\":[{\"op\":\"sort\",\"name\":\"检查"+turn+"\",\"input\":\"源\",\"field\":\"金额\",\"fn\":\"asc\"}]}")),false);
                assertEquals(10,turn);
                return new ChatTurn("",List.of(new ToolCall("c10","test_plan",patch("E9"))),false);
            }
        };
        String events=run(client);
        assertTrue(events.contains("\"mode\":\"propose\""),events);
        assertTrue(events.contains("试算通过"),events);
        assertFalse(events.contains("核验未通过"),events);
    }
    @Test void protectsHeadersAndProfilesAllRows()throws Exception{
        var session=tools.new Session(create());
        var invalid=session.execute("test_plan","""
                {"sources":[{"name":"源","sheet":"","header":2}]}
                """);
        assertFalse(invalid.path("ok").asBoolean());
        safe(invalid.toString());
        var plan=new Plan(List.of(new Source("左","",1),new Source("右","",1)),List.of(),List.of(),null,null);
        var csv=new StringBuilder("客户,合同号,状态,金额,电话,备注\n");
        for(int i=0;i<45;i++)csv.append("隐私客户甲,HT-X773,OK,58291.73,13912345678,个人备注\n");
        var group=List.of(new Upload("秘密文件.csv",csv.toString().getBytes()));
        var profile=json.valueToTree(com.sheetflow.excel.SourceProfiler.profile(plan,List.of(group,group)));
        safe(profile.toString());
        assertEquals(45,profile.at("/sources/0/columns/0/nonEmptyCount").asInt());
        assertEquals("OK",profile.at("/sources/0/columns/2/enums/0").asText());
        assertEquals(100,profile.at("/joins/0/leftMatchRate").asDouble());
        assertTrue(profile.findValues("leftKeys").stream().anyMatch(a->a.size()==2));
    }
    @Test void plainSplitOnlyPreviewsSerials()throws Exception{
        var serials=mock(SerialService.class);
        when(serials.preview("TEST",2)).thenReturn(List.of("0001","0002"));
        var plan=new Plan(List.of(new Source("源","",1)),List.of(),List.of(new Output("表","源",List.of())),null,null,
                new com.sheetflow.excel.FlowBatch.Split("源","分组","{序号}",Map.of(),"TEST"));
        var inputs=List.of(List.of(new Upload("秘密文件.csv","分组,金额\n隐私客户甲,58291.73\n乙,123".getBytes())));
        var ws=service.create(actor,"A",plan,inputs,null,null,null);
        var session=new AgentTools(json,serials).new Session(ws);
        var result=session.execute("test_plan","{}");
        safe(result.toString());
        assertEquals(2,result.at("/splitSummary/fileCount").asInt(),result.toString());
        verify(serials).preview("TEST",2);
        verifyNoMoreInteractions(serials);
        assertFalse(session.execute("compare_reference","{}").path("available").asBoolean(true));
    }
    @Test void bothProviderWiresAndUnsupported()throws Exception{
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var requests=new java.util.concurrent.CopyOnWriteArrayList<JsonNode>();
        server.createContext("/",exchange->{
            var payload=json.readTree(exchange.getRequestBody());
            requests.add(payload);
            boolean ollama=exchange.getRequestURI().getPath().equals("/api/chat");
            boolean unsupported=payload.path("model").asText().equals("legacy");
            var fn=json.createObjectNode().put("name","test_plan");
            switch(payload.path("model").asText()){
                case "null"->fn.putNull("arguments");
                case "empty"->fn.put("arguments","");
                case "escaped"->fn.put("arguments",json.writeValueAsString(json.writeValueAsString("{}")));
                default->{if(ollama)fn.putObject("arguments");else fn.put("arguments","{}");}
            }
            var message=Map.of("message",Map.of("tool_calls",List.of(Map.of("function",fn))));
            byte[] body=json.writeValueAsBytes(unsupported?Map.of("error","model does not support tools"):ollama?message:Map.of("choices",List.of(message)));
            exchange.sendResponseHeaders(unsupported?400:200,body.length);
            try(var out=exchange.getResponseBody()){out.write(body);}
        });
        server.start();
        try{
            String base="http://127.0.0.1:"+server.getAddress().getPort();
            var client=new ModelClient(json,null,null,new UrlSafety(true));
            for(String provider:List.of("OPENAI_COMPAT","OLLAMA"))for(String variant:List.of("test","null","empty","escaped")){
                var model=new ModelClient.Model(provider,base,variant,null);
                var turn=client.chatWithTools(model,List.of(),tools.toolDefinitions());
                assertEquals("{}",turn.toolCalls().get(0).arguments());
                assertEquals("test_plan",turn.toolCalls().get(0).name());
            }
            assertTrue(client.chatWithTools(new ModelClient.Model("OLLAMA",base,"legacy",null),List.of(),tools.toolDefinitions()).toolsUnsupported());
            for(var req:requests){
                assertFalse(req.has("format")||req.has("response_format"));
                assertEquals(9,req.get("tools").size());
            }
        }finally{server.stop(0);}
    }
    @Test void unsupportedFallsBack()throws Exception{
        var client=new ModelClient(json){
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                return new ChatTurn("",List.of(),true);
            }
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test){return "{\"message\":\"单轮成功\"}";}
        };
        assertTrue(run(client).contains("单轮成功"));
    }
    @Test void unwrapsArgumentsAndClearsSnapshotsOnFailure()throws Exception{
        var session=tools.new Session(create());
        for(String wrapper:List.of("planPatch","plan","patch")){
            var raw=json.writeValueAsString(Map.of(wrapper,json.readTree(patch("E9"))));
            var test=session.execute("test_plan",json.writeValueAsString(json.writeValueAsString(raw)));
            safe(test.toString());
            assertTrue(test.path("ok").asBoolean(),test.toString());
        }
        var best=session.bestVerified;
        for(String invalid:List.of(bad,"","{","{\"patch\":{},\"sources\":[]}")){
            var test=session.execute("test_plan",invalid);
            safe(test.toString());
            assertFalse(test.path("ok").asBoolean());
            assertFalse(session.execute("compare_reference","{}").path("available").asBoolean(true));
            assertSame(best,session.bestVerified);
        }
    }
    @Test void advisoryStopsFurtherExperimentsAndUsesCleanSynthesis()throws Exception{
        var candidate=json.readTree(patch("E9"));
        ((com.fasterxml.jackson.databind.node.ArrayNode)candidate.get("bindings")).remove(0);
        var client=new ModelClient(json){
            int turn,synth;
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                turn++;
                if(turn==3)assertTrue(messages.get(messages.size()-1).toString().contains("readyToPropose"));
                return new ChatTurn("",List.of(new ToolCall("id"+turn,turn==2?"compare_reference":"test_plan",
                        turn==1?candidate.toString():turn==2?"{}":bad)),false);
            }
            @Override String chat(Model model,List<Map<String,String>> messages,boolean test)throws IOException{
                synth++;
                assertFalse(messages.stream().anyMatch(m->m.containsKey("tool_calls")||"tool".equals(m.get("role"))));
                safe(messages.toString());
                throw new IOException("offline");
            }
        };
        var events=run(client);
        assertEquals(3,client.turn);
        assertEquals(1,client.synth);
        assertTrue(events.contains("\"mode\":\"propose\""),events);
        assertTrue(events.contains("流水号"));
        assertFalse(events.contains("筛选后为 0 行"));
    }
    @Test void duplicateFailedTrialDoesNotCompareOrPublishProbe()throws Exception{
        for(boolean full:List.of(false,true)){
            var candidate=json.readTree(patch("E9"));
            if(!full)while(candidate.get("bindings").size()>1)
                ((com.fasterxml.jackson.databind.node.ArrayNode)candidate.get("bindings")).remove(1);
            var client=new ModelClient(json){
                int turn;
                @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                    return new ChatTurn("",List.of(new ToolCall("id"+turn,"test_plan",++turn==1?candidate.toString():bad)),false);
                }
                @Override String chat(Model model,List<Map<String,String>> messages,boolean test){return "invalid";}
            };
            var events=run(client);
            assertEquals(4,client.turn);
            assertFalse(events.contains("compare_reference"));
            assertEquals(full,events.contains("\"mode\":\"propose\""),events);
            if(!full)assertTrue(events.contains("EMPTY_FILTER_0_ROWS"),events);
        }
    }
    @Test void structuralErrorsNeverEchoArguments()throws Exception{
        var session=tools.new Session(create());
        for(var entry:Map.of("ledger","arg","join","right","sort","排序方式","group","metrics").entrySet()){
            var patch=json.writeValueAsString(Map.of("steps",List.of(Map.of("name","试算","op",entry.getKey(),"input","源","field","金额","keys",List.of("合同号")))));
            var error=session.execute("test_plan",patch);
            safe(error.toString());
            assertTrue(error.path("error").asText().contains(entry.getValue()),error.toString());
        }
        var schema=json.createObjectNode().put("arg","隐私客户甲");
        safe(RepairPrompt.description("秘密文件.xlsx · 找不到列「隐私客户甲」",schema));
    }
    @Test void noReferenceUsesVerifiedStructureEvenWhenSynthesisChangesIt()throws Exception{
        var base=create();
        var ws=service.create(actor,"A",base.basePlan(),base.inputs(),base.layoutBytes(),null,null);
        var client=new ModelClient(json){
            int rounds;
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> defs){
                return new ChatTurn("",List.of(new ToolCall("id"+rounds,"test_plan",++rounds==1?patch("E9"):bad)),false);
            }
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test){
                assertEquals(1,rounds);
                assertTrue(messages.stream().noneMatch(item->item.containsKey("tool_calls")||item.get("role").equals("tool")));
                return "<think>hidden</think>\n```json\n"+patch("C9").replace("已核验","合成完成")+"\n```";
            }
        };
        var events=new StringBuilder();
        new FlowAssistant(json,client,"test",tools).stream(json.readTree("""
                {"state":{},"messages":[{"role":"user","content":"立即生成"}]}
                """),ws,events::append);
        String output=events.toString();
        safe(output);
        assertTrue(output.contains("合成完成")&&output.contains("E9"),output);
        assertFalse(output.contains("C9")||output.contains("compare_reference")||output.contains("hidden"));
    }
    @Test void comparedCandidateCannotRegress()throws Exception{
        var session=tools.new Session(create());
        for(String cell:List.of("E9","C9")){
            assertTrue(session.execute("test_plan",patch(cell)).path("ok").asBoolean());
            safe(session.execute("compare_reference","{}").toString());
            assertTrue(session.bestVerified.overallMatch());
            assertEquals(0,session.bestVerified.actionableCount());
            assertEquals("E9",session.bestVerified.patch().at("/bindings/3/cell").asText());
        }
    }
    @Test void defaultConcurrencyAllowsFourRequestsAndReleasesPermits()throws Exception{
        var started=new java.util.concurrent.CountDownLatch(4);
        var release=new java.util.concurrent.CountDownLatch(1);
        var client=new ModelClient(json){
            @Override String chat(Model model,List<Map<String,String>> messages,boolean test)throws InterruptedException{
                started.countDown();
                release.await();
                return "{\"message\":\"已完成\"}";
            }
        };
        var assistant=new FlowAssistant(json,client,"test");
        var request=json.readTree("""
            {"state":{},"messages":[{"role":"user","content":"核对"}]}
            """);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(4);
        var requests=new ArrayList<java.util.concurrent.Future<String>>();
        java.util.concurrent.Callable<String> run=()->{
            var events=new StringBuilder();
            assistant.stream(request,events::append);
            return events.toString();
        };
        try{
            for(int i=0;i<4;i++)requests.add(pool.submit(run));
            assertTrue(started.await(5,java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(run.call().contains("请稍后重试"));
            release.countDown();
            for(var pending:requests)assertTrue(pending.get(5,java.util.concurrent.TimeUnit.SECONDS).contains("已完成"));
            assertTrue(run.call().contains("已完成"));
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void pivotValuesAreNotDisclosedByStageSchemas()throws Exception{
        var ws=create();
        var session=tools.new Session(ws);
        var dry=session.execute("dry_run_steps","""
            {"steps":[{"name":"矩阵","input":"源","op":"pivot","keys":["合同号"],"field":"客户名称","fn":"count"},
                {"name":"填充","input":"矩阵","op":"ffill","keys":["合同号"]}]}
            """);
        assertTrue(dry.path("ok").asBoolean(),dry.toString());
        safe(dry.toString());
        assertEquals(1,dry.at("/stages/2/fields").size());
        var compiler=new DesignCompiler(json,ws,null,json.createArrayNode(),List.of());
        var work=compiler.work(json.readTree("""
            {"version":1,"steps":[{"name":"矩阵","from":"S1","op":"pivot","by":["合同号"],"pivotColumn":"客户名称","aggregate":"count"}]}
            """),DesignProtocol.operations());
        var catalog=compiler.tableCatalog(work);
        safe(catalog.toString());
        String alias=catalog.at("/矩阵/columns/1").asText();
        assertEquals("隐私客户甲",work.tables().get("矩阵").model().resolve(alias,"$.column"));
    }
    @Test void gridRedactsBeforeDisclosureAndSamplesRequirePermission()throws Exception{
        assertFalse(tools.toolDefinitions(false).toString().contains("inspect_stage_sample"));
        assertTrue(tools.toolDefinitions(true).toString().contains("inspect_stage_sample"));
        assertTrue(tools.toolDefinitions(false).toString().contains("inspect_sheet_grid"));
        var plan=new Plan(List.of(new Source("源","数据",2)),List.of(),List.of(new Output("输出","源",List.of())),null,List.of());
        var out=new ByteArrayOutputStream();
        try(var book=new org.apache.poi.xssf.usermodel.XSSFWorkbook()){
            var sheet=book.createSheet("数据");
            sheet.createRow(0).createCell(0).setCellValue("机密标题");
            sheet.addMergedRegion(org.apache.poi.ss.util.CellRangeAddress.valueOf("A1:C1"));
            var header=sheet.createRow(1);
            int col=0;
            for(String name:List.of("客户","金额","日期","合计","备注"))header.createCell(col++).setCellValue(name);
            var date=book.createCellStyle();
            date.setDataFormat(book.createDataFormat().getFormat("yyyy-mm-dd"));
            for(int i=2;i<22;i++){
                var row=sheet.createRow(i);
                row.createCell(0).setCellValue("隐私客户甲");
                row.createCell(1).setCellValue(58291.73);
                var day=row.createCell(2);
                day.setCellValue(java.time.LocalDate.of(2026,1,1));day.setCellStyle(date);
                row.createCell(3).setCellFormula("B"+(i+1)+"*2");
                row.createCell(4);
            }
            book.write(out);
        }
        var ws=service.create(actor,"A",plan,List.of(List.of(new Upload("秘密文件.xlsx",out.toByteArray()))),null,null,null);
        var mask=new ModelMask(List.of("机密","隐私客户甲"));
        var closed=tools.new Session(ws,json.createArrayNode(),false,false,List.of(),"",false,mask);
        var grid=closed.execute("inspect_sheet_grid","{\"source\":1}");
        assertEquals(15,grid.path("rows").size(),grid.toString());
        assertEquals("A1:C1",grid.at("/mergedRegions/0").asText());
        assertFalse(grid.toString().contains("机密"));
        assertEquals("客户",grid.at("/rows/1/values/0").asText());
        assertEquals(json.valueToTree(List.of("[文本]","[数值]","[日期]","[公式]","")),grid.at("/rows/2/values"));
        safe(grid.toString());
        String args="{\"stage\":\"stage1\",\"limit\":99}";
        assertEquals("UNKNOWN_TOOL",closed.execute("inspect_stage_sample",args).path("error").asText());
        var enabled=tools.new Session(ws,json.createArrayNode(),false,false,List.of(),"",true,mask);
        grid=enabled.execute("inspect_sheet_grid","{\"source\":\"S1\",\"startRow\":3,\"rowCount\":1}");
        assertEquals(1,grid.path("rows").size());
        assertTrue(grid.path("mergedRegions").isEmpty());
        assertTrue(grid.at("/rows/0/values/0").asText().startsWith("SF_"));
        assertEquals("58291.73",grid.at("/rows/0/values/1").asText());
        assertEquals("116583.46",grid.at("/rows/0/values/3").asText());
        var sample=enabled.execute("inspect_stage_sample",args);
        assertEquals(15,sample.path("rows").size(),sample.toString());
        assertFalse(sample.toString().contains("隐私客户甲"));
        assertFalse(sample.toString().contains("秘密文件"));
        assertEquals(grid.at("/rows/0/values/0"),sample.at("/rows/0/0"));
        assertEquals(10,enabled.execute("inspect_stage_sample","{\"stage\":1}").path("rows").size());
    }
}
