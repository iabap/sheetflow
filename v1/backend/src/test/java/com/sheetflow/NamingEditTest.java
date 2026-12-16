package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class NamingEditTest {
    private final ObjectMapper json=new ObjectMapper();
    @TempDir Path root;
    private static final String REQUEST="按询证函编号分别生成 Excel，文件命名为「两位询证函编号 客户名称-询证函.xlsx」，编号不足两位前补零，例如「01 示例-询证函.xlsx」，其他处理逻辑保持不变。";
    private static final String DATA="""
            询证函编号,客户名称,批次,批次:02
            7,甲,3,旧列
            3,乙,5,旧列
            120,丙,006,旧列
            009,丁,2,旧列
            X,戊,21,旧列
            """;
    private static Plan plan(String pattern){
        var step=new Step("保留有效","filter","源",null,null,null,null,"客户名称","notEmpty","",true,null,null,null);
        return new Plan(List.of(new Source("源","",1)),List.of(step),List.of(new Output("输出","保留有效",List.of())),
                "保留原方案",List.of(),new FlowBatch.Split("源","询证函编号",pattern,Map.of("保留有效","询证函编号")));
    }
    private AgentWorkspaceService.Workspace workspace(Plan plan)throws IOException{
        var file=Files.writeString(root.resolve("test.csv"),DATA);
        return new AgentWorkspaceService.Workspace("session","owner","code",plan,
                List.of(List.of(new AgentWorkspaceService.Stored("秘密文件.csv",file))),null,null,null,0,Instant.now(),Instant.now());
    }
    @Test void intentDoesNotCaptureNewGroupingOrMixedRequests(){
        var base=plan(null);
        assertTrue(NamingEdit.only(base,REQUEST));
        assertTrue(NamingEdit.only(base,"只改文件名为 {分组:02} {客户名称}.xlsx"));
        assertTrue(NamingEdit.only(base,"文件名称换成批次和序号，分组保持不变"));
        assertTrue(NamingEdit.only(base,"只改文件名为 {分组:02} {汇总金额}"));
        assertTrue(NamingEdit.only(base,"文件命名按{分组:02} {客户名称}"));
        assertTrue(NamingEdit.only(base,"拆分后的文件名用批次和序号"));
        assertFalse(NamingEdit.only(base,REQUEST.replace("按询证函编号","按客户名称")));
        assertFalse(NamingEdit.only(base,"改按客户名称分文件，文件名用批次"));
        assertFalse(NamingEdit.only(base,"文件名用批次，分组字段改为客户名称"));
        assertFalse(NamingEdit.only(base,"先过滤空记录再改文件名"));
        assertFalse(NamingEdit.only(base,"按地区每组一份，文件名带地区名"));
        assertFalse(NamingEdit.only(base,"文件名保持不变，第二列留空"));
        assertFalse(NamingEdit.only(base,"把工作表名称改成商品明细"));
        assertFalse(NamingEdit.only(new Plan(base.sources(),base.steps(),base.outputs(),null,List.of()),REQUEST));
    }
    @Test void onlyPatternInModelReplyCanAffectVerifiedWorkspace()throws Exception{
        var base=plan("{序号}_{分组}");
        var fields=json.readTree("""
            {"源":["询证函编号","客户名称","批次"],"无关表":["不相关字段"]}
            """);
        var input=NamingEdit.messages(json,base,fields,REQUEST).toString();
        assertTrue(input.contains("批次"));
        assertFalse(input.contains("不相关字段")||input.contains("保留有效"));
        var suggestion=NamingEdit.proposal(json,base,"""
            {"message":"更换数据源","split":{"input":"其他数据","field":"客户名称","keys":{},"serialRule":"fake",
                     "pattern":"{分组:02} {客户名称}-询证函.xlsx"},
             "steps":[{"op":"dedup"}],"outputs":[],"remove":{"steps":["保留有效"]}}
            """);
        assertFalse(suggestion.has("steps")||suggestion.has("remove"));
        assertEquals("源",suggestion.at("/split/input").asText());
        assertEquals("询证函编号",suggestion.at("/split/field").asText());
        assertEquals(json.valueToTree(base.split().keys()),suggestion.at("/split/keys"));
        assertFalse(suggestion.path("split").hasNonNull("serialRule"));
        var session=new AgentTools(json,null).new Session(workspace(base));
        var trial=session.execute("test_plan",suggestion.toString());
        assertTrue(trial.path("ok").asBoolean(),trial.toString());
        assertEquals(plan("{分组:02} {客户名称}-询证函.xlsx"),session.bestVerified.plan());
    }
    @Test void assistantRoutesOnlyNamingThroughOneConstrainedModelCallAndTrial()throws Exception{
        var base=plan("{序号}_{分组}");
        var request=json.createObjectNode();
        request.putArray("messages").addObject().put("role","user").put("content",REQUEST);
        var state=request.putObject("state");
        state.set("plan",json.valueToTree(base));
        state.putObject("fields").putArray("源").add("询证函编号").add("客户名称").add("批次");
        var client=new ModelClient(json){
            int calls;
            @Override String structured(Model model,List<Map<String,String>> messages,JsonNode schema){
                calls++;
                assertEquals(NamingEdit.schema(),schema);
                assertFalse(messages.toString().contains("保留有效"));
                ReferenceComparatorTest.safe(messages.toString());
                return """
                    {"pattern":"{分组:02} {客户名称}-询证函","steps":[{"name":"不要执行"}],
                     "split":{"field":"客户名称"},"remove":{"split":true}}
                    """;
            }
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test){throw new AssertionError();}
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> defs){throw new AssertionError();}
        };
        var events=new StringBuilder();
        new FlowAssistant(json,client,"本地测试",new AgentTools(json,null)).stream(request,workspace(base),events::append);
        assertEquals(1,client.calls,events.toString());
        ReferenceComparatorTest.safe(events.toString());
        for(String line:events.toString().split("\n"))if(line.startsWith("data: ")){
            var result=json.readTree(line.substring(6)).at("/snapshot/proposal");
            if(!result.isObject())continue;
            assertEquals("propose",result.path("mode").asText(),result.toString());
            assertEquals("{分组:02} {客户名称}-询证函",result.at("/split/pattern").asText());
            assertEquals("询证函编号",result.at("/split/field").asText());
            assertTrue(result.path("steps").isEmpty()&&result.path("remove").isEmpty());
            return;
        }
        fail(events.toString());
    }
    @Test void optionalModelReviewCannotChangeOrDiscardAVerifiedPatch()throws Exception{
        var base=plan("{序号}_{分组}");
        for(String reply:List.of("{}", "{\"issues\":[{}]}", "{\"issues\":[\"请核对编号长度\"]}")){
            var request=json.createObjectNode();
            request.putArray("messages").addObject().put("role","user").put("content","补到两位");
            var state=request.putObject("state").put("deepReview",true).put("modelReview",true);
            state.putObject("onlyEdit").put("type","pattern");
            state.set("plan",json.valueToTree(base));
            var client=new ModelClient(json){
                int calls;
                @Override String structured(Model model,List<Map<String,String>> messages,JsonNode schema){
                    assertFalse(messages.toString().contains("秘密文件"));
                    if(++calls==1)return "{\"pattern\":\"{分组:02}\"}";
                    assertTrue(schema.has("properties")&&schema.path("properties").has("issues"));
                    assertTrue(messages.toString().contains("{分组:02}"));
                    return reply;
                }
            };
            var events=new StringBuilder();
            new FlowAssistant(json,client,"复核测试",new AgentTools(json,null)).stream(request,workspace(base),events::append);
            assertEquals(2,client.calls);
            assertTrue(events.toString().contains("namingOnly"));
            assertTrue(events.toString().contains("{分组:02}"));
            if(reply.contains("请核对编号长度"))assertTrue(events.toString().contains("请核对编号长度"));
            else assertTrue(events.toString().contains("未完成额外复核"));
        }
    }
    @Test void previewZipAndInspectionAgreeOnNumericPaddingAndOriginalKeys()throws Exception{
        var p=plan("{分组:02} {客户名称}-询证函.xlsx");
        var uploads=workspace(p).inputs();
        var engine=new FlowEngine();
        var full=engine.run(p,uploads);
        assertNull(full.error());
        var batch=new FlowBatch(engine,p,null);
        var trial=batch.preview(full,0);
        var expected=List.of("07 甲-询证函.xlsx","03 乙-询证函.xlsx","120 丙-询证函.xlsx","009 丁-询证函.xlsx","X 戊-询证函.xlsx");
        assertEquals(expected,trial.files().stream().map(FlowBatch.FileInfo::name).toList());
        assertEquals(List.of("7","3","120","009","X"),trial.files().stream().map(FlowBatch.FileInfo::key).toList());
        try(var zip=new ZipInputStream(new ByteArrayInputStream(batch.archive()))){
            for(String name:expected)assertEquals(name,zip.getNextEntry().getName());
            assertNull(zip.getNextEntry());
        }
        var alternate=plan("{序号:02}_{批次:04}_{批次:02}_{询证函编号:02}");
        var trial2=new FlowBatch(engine,alternate,null).preview(full,0);
        assertEquals("01_0003_旧列_07.xlsx",trial2.files().get(0).name());
        assertEquals("03_0006_旧列_120.xlsx",trial2.files().get(2).name());
        var check=FlowDataInspector.inspect(alternate,false,uploads,engine,trial2);
        assertEquals(0,check.summary().files().get(0).missing());
        assertEquals("001_7.xlsx",new FlowBatch(engine,plan(null),null).preview(full,0).files().get(0).name());
        assertEquals("{私有表.编号:02}",FlowBatch.localPattern("{S2.编号:02}",Map.of("S2.编号","私有表.编号")));
    }
    @Test void invalidRepliesAndMissingOrUnsafeTokensNeverChangeTheDraft()throws Exception{
        var base=plan(null);
        for(String raw:List.of("{}","{\"pattern\":false}","{\"pattern\":\" \"}","{\"pattern\":\"A\",\"pattern\":\"B\"}","{\"pattern\":\"X\"}[]"))
            assertNull(NamingEdit.proposal(json,base,raw));
        var session=new AgentTools(json,null).new Session(workspace(base));
        for(String pattern:List.of("{分组:00}","{批次:61}","{不存在:02}","{:02}","{序号:99999999999999}","{分组:02","{流水号:02}")){
            var patch=NamingEdit.proposal(json,base,json.createObjectNode().put("pattern",pattern).toString());
            var result=session.execute("test_plan",patch.toString());
            assertFalse(result.path("ok").asBoolean(),pattern);
            assertFalse(result.path("error").asText().contains("TRIAL_FAILED"),result.toString());
            assertNull(session.bestVerified);
        }
    }
}
