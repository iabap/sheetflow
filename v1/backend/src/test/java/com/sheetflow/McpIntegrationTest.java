package com.sheetflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@TestPropertySource(properties="sheetflow.test.mcp=true")
class McpIntegrationTest extends PlatformTest {
    static final String TOKENS="/api/me/tokens", MCP="/api/mcp/", SCHEMA=MCP+"schema";
    private JsonNode issue(MockHttpSession session)throws Exception{
        return ok(session,post(TOKENS),Map.of("name","测试客户端","expiresDays",1));
    }
    private String bearer(MockHttpSession session)throws Exception{return "Bearer "+issue(session).get("token").asText();}
    private JsonNode call(String header,MockHttpServletRequestBuilder request)throws Exception{
        var result=mvc.perform(request.header("Authorization",header)).andExpect(status().isOk()).andReturn();
        assertNull(result.getRequest().getSession(false));
        return json.readTree(result.getResponse().getContentAsByteArray());
    }
    @Test void tokenLifecycleAndSessionBoundaries()throws Exception{
        var user=create(admin(),"mcp-lifecycle","DESIGNER");
        mvc.perform(post(TOKENS).session(user)).andExpect(status().isForbidden());
        send(user,post(TOKENS),Map.of("name","  ")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").exists());
        send(user,post(TOKENS),Map.of("name","test","expiresDays",3651)).andExpect(status().isBadRequest());
        send(user,post(TOKENS),Map.of("name","test","expiresDays",1.5)).andExpect(status().isBadRequest());
        var result=issue(user);
        String raw=result.path("token").asText(),auth="Bearer "+raw;
        long id=result.path("id").asLong();
        assertTrue(raw.matches("sf_pat_[A-Za-z0-9_-]{43}"));
        assertEquals(raw.substring(0,14),result.path("prefix").asText());
        assertTrue(db.queryForObject("SELECT token_hash FROM api_token WHERE id=?",String.class,id).matches("[0-9a-f]{64}"));
        mvc.perform(get(TOKENS).header("Authorization",auth)).andExpect(status().isUnauthorized());
        mvc.perform(multipart(MCP+"dry-run").session(user).param("code","DEMO").param("plan",PLAN)).andExpect(status().isForbidden());
        mvc.perform(get(SCHEMA).session(user).header("Authorization","Bearer invalid")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("访问令牌无效或已过期"));
        var schema=call(auth,get(SCHEMA));
        assertEquals(17,schema.path("operators").size());
        assertEquals(14,schema.at("/planSchema/properties/steps/items/properties").size());
        assertTrue(schema.path("subjects").toString().contains("DEMO"));
        assertEquals(32000,schema.at("/limits/maxPlanBytes").asInt());
        var list=ok(user,get(TOKENS),null);
        assertFalse(list.toString().contains(raw));
        assertFalse(list.get(0).has("token")||list.get(0).has("tokenHash"));
        assertTrue(list.at("/0/lastUsedAt").isTextual());
        send(admin(),delete(TOKENS+"/"+id),null).andExpect(status().isBadRequest());
        send(user,delete(TOKENS+"/"+id),null).andExpect(status().isNoContent());
        mvc.perform(get(SCHEMA).header("Authorization",auth)).andExpect(status().isUnauthorized());
        var expired=bearer(user);
        db.update("UPDATE api_token SET expires_at='2020-01-01' WHERE owner_by='mcp-lifecycle'");
        mvc.perform(get(SCHEMA).header("Authorization",expired)).andExpect(status().isUnauthorized());
        for(int i=0;i<10;i++)issue(user);
        send(user,post(TOKENS),Map.of("name","too many")).andExpect(status().isBadRequest());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE action_code='TOKEN_REVOKE' AND object_id=?",Integer.class,""+id));
    }
    @Test void externalIdentityKeepsSubjectDisplayAndExactGrants(){
        var access=new SecurityConfig.SubjectAccess("groups",false,db);
        var service=new ApiTokenService(db,access,new AuditService(db,access),json);
        var idToken=OidcIdToken.withTokenValue("synthetic").subject("McpExternal").claim("name","外部设计师")
                .claim("groups",List.of("xzf:DEMO:publisher","ROLE_DESIGNER")).build();
        var oidc=new DefaultOidcUser(List.of(),idToken);
        var login=UsernamePasswordAuthenticationToken.authenticated(oidc,null,List.of());
        var created=service.create(login,"OIDC",null);
        var restored=service.authenticate(created.token());
        assertEquals("McpExternal",access.actorId(restored));
        assertEquals("McpExternal",access.username(restored));
        assertEquals("外部设计师",access.displayName(restored));
        assertEquals(access.groups(login),access.groups(restored));
        assertTrue(access.canPublish(restored,"DEMO"));
        assertFalse(access.canPublish(restored,"OTHER"));
        assertTrue(access.designer(restored));
        assertFalse(access.isAdmin(restored));
    }
    @Test void localPrivilegesAreLive()throws Exception{
        var user=create(admin(),"mcp-grants","DESIGNER");
        String auth=bearer(user);
        var list=MCP+"templates?code=DEMO";
        call(auth,get(list));
        db.update("UPDATE app_user SET all_subjects=FALSE WHERE username='mcp-grants'");
        mvc.perform(get(list).header("Authorization",auth)).andExpect(status().isForbidden());
        db.update("INSERT INTO app_user_subject SELECT u.id,s.id FROM app_user u,subject s WHERE u.username='mcp-grants' AND s.code='DEMO'");
        call(auth,get(list));
        db.update("UPDATE app_user SET role='OPERATOR' WHERE username='mcp-grants'");
        mvc.perform(get(list).header("Authorization",auth)).andExpect(status().isForbidden());
        mvc.perform(get(SCHEMA).header("Authorization",auth)).andExpect(status().isForbidden());
        db.update("UPDATE app_user SET enabled=FALSE WHERE username='mcp-grants'");
        mvc.perform(get(SCHEMA).header("Authorization",auth)).andExpect(status().isUnauthorized());
    }
    @Test void inspectTrialAndRetainVerifiedDraft()throws Exception{
        var session=admin();
        String auth=bearer(session);
        var source=file(session,"source0");
        var hints=call(auth,multipart(MCP+"inspect-source").file(file(session,"file")).param("code","DEMO").param("includeGrid","true"));
        assertEquals("示例",hints.at("/sheets/0/sheet").asText());
        assertFalse(hints.at("/grid/rows").isEmpty());
        var layout=file(session,"layout");
        assertFalse(call(auth,multipart(MCP+"inspect-layout").file(layout).param("code","DEMO")).at("/book/sheets").isEmpty());
        String valid=PLAN.replace("[]}", "[{\"field\":\"订单金额\"}]}");
        var trial=call(auth,multipart(MCP+"dry-run").file(source).param("code","DEMO").param("plan",valid));
        assertTrue(trial.path("ok").asBoolean(),trial.toString());
        assertEquals(2,trial.at("/stages/0/sampleRows").size());
        assertEquals("订单金额",trial.at("/outputs/0/fields/0").asText());
        assertTrue(trial.path("audit").isObject());
        String split=PLAN.replaceFirst("\\{","{\"split\":{\"input\":\"订单\",\"field\":\"客户编号\"},");
        assertEquals(2,call(auth,multipart(MCP+"dry-run").file(source).param("code","DEMO").param("plan",split)).path("files").size());
        var broken=valid.replace("订单金额","未知列");
        for(String bad:List.of(broken,PLAN.replace("\"steps\":[]","\"steps\":[{\"name\":\"错误\",\"op\":\"oops\",\"input\":\"订单\"}]"))){
            var failure=call(auth,multipart(MCP+"dry-run").file(source).param("code","DEMO").param("plan",bad));
            assertFalse(failure.path("ok").asBoolean());
            assertTrue(failure.path("error").asText().contains("未知")||failure.path("error").asText().contains("找不到"));
        }
        for(String bad:List.of("{}","{",PLAN+" ".repeat(32000),PLAN.replace(":1",":\"1\""),
                PLAN.replace("订单","a").replace("\"a\"","123"),PLAN.replaceFirst("\\{","{\"unexpected\":true,")))
            mvc.perform(multipart(MCP+"dry-run").header("Authorization",auth).param("code","DEMO").param("plan",bad)).andExpect(status().isBadRequest());
        String bound=PLAN.replaceFirst("\\{","{\"bindings\":[{\"sheet\":\"示例\",\"cell\":\"A2\",\"input\":\"订单\",\"field\":\"商品\",\"mode\":\"first\"}],");
        String url=MCP+"sync-draft";
        var draft=call(auth,multipart(url).file(source).file(layout).file(file(session,"reference"))
                .param("code","DEMO").param("plan",bound).param("title","新草稿"));
        String id=draft.get("draftId").asText();
        assertTrue(draft.get("verified").asBoolean());
        assertEquals("/#studio?code=DEMO&draft="+id,draft.get("url").asText());
        String read="/api/flows/drafts/"+id+"?code=DEMO";
        var saved=ok(session,get(read),null);
        assertEquals("final",saved.at("/chat/ui/view").asText());
        mvc.perform(multipart(url).header("Authorization",auth).param("code","DEMO").param("plan",broken)
                .param("title","失败").param("draftId",id)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").exists());
        assertEquals("新草稿",ok(session,get(read),null).get("title").asText());
        var update=call(auth,multipart(url).param("code","DEMO").param("plan",bound).param("title","更新").param("draftId",id));
        assertTrue(update.path("verified").asBoolean());
        assertEquals(saved.get("files"),ok(session,get(read),null).get("files"));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE action_code='MCP_SYNC_DRAFT' AND object_id=?",Integer.class,id));
        call(auth,multipart(url).file(source).param("code","DEMO").param("plan",bound).param("title","替换源").param("draftId",id));
        var replaced=ok(session,get(read),null);
        assertNotEquals(saved.at("/files/sources"),replaced.at("/files/sources"));
        assertEquals(saved.at("/files/layout"),replaced.at("/files/layout"));
        assertEquals(saved.at("/files/reference"),replaced.at("/files/reference"));
        var cleared=call(auth,multipart(url).param("code","DEMO").param("plan",PLAN).param("title","仅保留方案")
                .param("draftId",id).param("retainExisting","false"));
        assertFalse(cleared.path("verified").asBoolean());
        var empty=ok(session,get(read),null);
        assertTrue(empty.at("/files/sources/0").isEmpty());
        assertTrue(empty.at("/files/layout").isNull());
        assertEquals(saved.get("chat"),empty.get("chat"));
    }
    @Test void onlyVisibleActiveTemplates()throws Exception{
        var auth=bearer(create(admin(),"mcp-templates","DESIGNER"));
        for(var name:List.of("PRIVATE","SHARED","RESTRICTED","ARCHIVE"))
            db.update("""
                INSERT INTO flow_template(subject_id,name,revision,definition,created_by,visibility,archived)
                SELECT id,?,1,?,'trial',?,? FROM subject WHERE code='DEMO'
                """,name,PLAN,name.equals("ARCHIVE")?"SHARED":name,name.equals("ARCHIVE"));
        var list=call(auth,get(MCP+"templates?code=DEMO"));
        assertEquals(1,list.size());
        var detail=call(auth,get(MCP+"templates/"+list.at("/0/id").asLong()+"?code=DEMO"));
        assertEquals(json.readTree(PLAN),detail.get("plan"));
        var id=db.queryForObject("SELECT id FROM flow_template WHERE name='RESTRICTED'",Long.class);
        mvc.perform(get(MCP+"templates/"+id+"?code=DEMO").header("Authorization",auth)).andExpect(status().isBadRequest());
        db.update("INSERT INTO flow_template_grant(subject_id,template_name,username,permission,granted_by) SELECT id,'RESTRICTED','mcp-templates','USE','trial' FROM subject WHERE code='DEMO'");
        call(auth,get(MCP+"templates/"+id+"?code=DEMO"));
    }

    private MockHttpServletRequestBuilder rpc(String method,Object params)throws Exception{
        return post(MCP+"rpc").contentType("application/json").accept("application/json","text/event-stream")
                .content(json.writeValueAsBytes(Map.of("jsonrpc","2.0","id","a","method",method,"params",params)));
    }
    private JsonNode remote(String auth,String name,Object args)throws Exception{
        var response=call(auth,rpc("tools/call",Map.of("name","sheetflow_"+name,"arguments",args)));
        assertFalse(response.at("/result/isError").asBoolean(true),response.toString());
        return json.readTree(response.at("/result/content/0/text").asText());
    }
    @Test void streamableHttpProtocolAndBoundaries()throws Exception{
        var session=admin();
        String auth=bearer(session);
        mvc.perform(rpc("ping",Map.of()).session(session)).andExpect(status().isUnauthorized());
        mvc.perform(rpc("ping",Map.of()).header("Authorization",auth).header("Origin","https://other.example"))
                .andExpect(status().isForbidden());
        mvc.perform(get(MCP+"rpc").header("Authorization",auth)).andExpect(status().isMethodNotAllowed());
        mvc.perform(rpc("ping",Map.of()).header("Authorization",auth).header("MCP-Protocol-Version","bad")).andExpect(status().isBadRequest());
        var init=call(auth,rpc("initialize",Map.of("protocolVersion","2025-06-18")).header("Origin","http://localhost"));
        assertEquals("2025-06-18",init.at("/result/protocolVersion").asText());
        mvc.perform(post(MCP+"rpc").header("Authorization",auth).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("jsonrpc","2.0","method","notifications/initialized"))))
                .andExpect(status().isAccepted()).andExpect(content().string(""));
        assertEquals(14,call(auth,rpc("tools/list",Map.of())).at("/result/tools").size());
        assertEquals(17,remote(auth,"get_schema",Map.of()).path("operators").size());
        assertEquals(-32602,call(auth,rpc("tools/call",Map.of("name","sheetflow_inspect_source",
                "arguments",Map.of("code","DEMO","filePath","/local.xlsx")))).at("/error/code").asInt());
    }
    @Test void remoteDraftRoundTrip()throws Exception{
        var session=admin();
        String auth=bearer(session);
        var source=file(session,"source0");
        var inline=Map.of("name",source.getOriginalFilename(),"base64",Base64.getEncoder().encodeToString(source.getBytes()));
        var plan=json.readTree(PLAN);
        var saved=remote(auth,"sync_draft",Map.of("code","DEMO","title","远程","sourceFiles",List.of(List.of(inline)),"plan",plan));
        assertTrue(saved.path("verified").asBoolean());
        assertTrue(saved.path("url").asText().startsWith("http://localhost/#studio?"));
        String id=saved.get("draftId").asText();
        var ref=Map.of("code","DEMO","draftId",id);
        var loaded=remote(auth,"get_draft",ref);
        assertEquals(plan,loaded.get("plan"));
        assertTrue(remote(auth,"dry_run",Map.of("code","DEMO","draftId",id,"preview","none",
                "plan",Map.of("baseRef",loaded.get("planRef")))).get("ok").asBoolean());
        assertEquals("示例",remote(auth,"inspect_source",ref).at("/sheets/0/sheet").asText());
        assertTrue(remote(auth,"dry_run",Map.of("code","DEMO","draftId",id,"plan",plan)).path("ok").asBoolean());
        assertTrue(remote(auth,"sync_draft",Map.of("code","DEMO","title","更新","draftId",id,"plan",plan)).path("verified").asBoolean());
        var sample=Map.of("code","DEMO","draftId",id,"plan",plan);
        var exported=remote(auth,"export_sample",sample);
        assertTrue(exported.path("previewOnly").asBoolean());
        assertEquals("结果",remote(auth,"render_preview",sample).at("/sheets/0/name").asText());
        assertEquals(0,remote(auth,"validate_formulas",sample).get("issueCount").asInt());
        var compare=new HashMap<String,Object>(sample);
        compare.put("referenceFile",Map.of("name","history.xlsx","base64",exported.get("base64")));
        assertTrue(remote(auth,"compare_reference",compare).get("valuesMatch").asBoolean());
        var layout=file(session,"layout");
        var data=Map.of("name","layout.xlsx","base64",Base64.getEncoder().encodeToString(layout.getBytes()));
        assertTrue(remote(auth,"analyze_regions",Map.of("code","DEMO","file",data)).has("candidates"));
        var other=bearer(create(session,"rpc-other","DESIGNER"));
        var denied=call(other,rpc("tools/call",Map.of("name","sheetflow_get_draft","arguments",ref)));
        assertTrue(denied.at("/result/isError").asBoolean());
    }

    @Test void businessNamesCheckOnlyGeneratedFields()throws Exception{
        var p=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(PLAN);
        var source=(com.fasterxml.jackson.databind.node.ObjectNode)p.at("/sources/0");
        source.put("name","fbl5n");
        var step=p.putArray("steps").addObject().put("name","fA").put("input","fbl5n").put("op","if").put("as","x");
        assertEquals(List.of("sources[0].name","steps[0].name","steps[0].as"),McpProtocol.namingIssues(McpProtocol.parse(json,p.toString()).plan()));
        source.put("name","客户明细账（FBL5N）");
        step.put("input","客户明细账（FBL5N）").put("as","提前开票标记").put("field","ID");
        for(String bad:List.of("g","r2","fA","step01","筛选 2")){
            step.put("name",bad);
            assertEquals(List.of("steps[0].name"),McpProtocol.namingIssues(McpProtocol.parse(json,p.toString()).plan()));
        }
        step.put("name","标记提前开票未确认");
        assertTrue(McpProtocol.namingIssues(McpProtocol.parse(json,p.toString()).plan()).isEmpty());
    }
    @Test void compactPatchAndCacheIsolation()throws Exception{
        var session=admin();
        String auth=bearer(session);
        var functions=call(auth,get(SCHEMA)).at("/formula/functions");
        for(String f:List.of("IF","ROUND","SUBSTITUTE","TEXT","RIGHT","DATEVALUE"))assertTrue(functions.toString().contains("\""+f+"\""),f);
        assertFalse(functions.toString().contains("INDIRECT"));
        var p=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(PLAN);
        var steps=p.putArray("steps");
        for(int i=0;i<2;i++)steps.addObject().put("name","s"+i).put("op","filter").put("input",i==0?"订单":"s0")
                .put("fn","notEmpty").put("field","客户编号");
        ((com.fasterxml.jackson.databind.node.ObjectNode)p.at("/outputs/0")).put("input","s1");
        var source=file(session,"source0");
        var file=Map.of("name",source.getOriginalFilename(),"base64",Base64.getEncoder().encodeToString(source.getBytes()));
        var args=new HashMap<String,Object>();
        args.put("code","DEMO");args.put("sourceFiles",List.of(List.of(file)));args.put("plan",p);
        args.put("preview","none");
        var cold=remote(auth,"dry_run",args);
        assertTrue(cold.path("ok").asBoolean(),cold.toString());
        assertFalse(cold.has("workbook"));
        assertFalse(cold.at("/stages/0").has("sampleRows"));
        assertEquals(json.readTree("[\"steps[0].name\",\"steps[1].name\"]"),cold.get("namingIssues"));
        var ref=cold.get("planRef").asText();
        var blocked=call(auth,rpc("tools/call",Map.of("name","sheetflow_sync_draft","arguments",
                Map.of("code","DEMO","title","不能保存代号","plan",Map.of("baseRef",ref)))));
        assertTrue(blocked.at("/result/isError").asBoolean());
        assertTrue(blocked.at("/result/content/0/text").asText().contains("NAMING_REQUIRED"),blocked.toString());
        args.put("plan",Map.of("baseRef",ref,"patch",List.of(Map.of("op","replace","path","/steps/1/fn","value","empty"))));
        var patched=remote(auth,"dry_run",args);
        assertTrue(patched.path("reusedSources").asBoolean());
        assertEquals(1,patched.path("reusedSteps").asInt());
        assertEquals(0,patched.at("/stages/2/count").asInt());
        args.put("plan",Map.of("baseRef",ref));args.put("preview","selectedSheet");args.put("sheet","结果");args.put("rowLimit",1);
        var original=remote(auth,"dry_run",args);
        assertEquals(2,original.at("/stages/2/count").asInt());
        assertEquals(1,original.at("/workbook/sheets/0/lines").size());
        assertTrue(original.at("/workbook/sheets/0/truncated").asBoolean());
        var sample=remote(auth,"export_sample",Map.of("code","DEMO","sourceFiles",args.get("sourceFiles"),"plan",args.get("plan")));
        args.put("referenceFile",Map.of("name","expected.xlsx","base64",sample.get("base64")));
        var checked=remote(auth,"dry_run",args);
        assertTrue(checked.at("/comparison/valuesMatch").asBoolean());
        assertTrue(checked.has("formulas"));
        assertEquals(2,checked.get("reusedSteps").asInt());
        var malformed=new HashMap<>(args);
        malformed.put("plan",Map.of("baseRef",ref,"patch",List.of(Map.of("op","remove","path","/steps/50"))));
        assertTrue(call(auth,rpc("tools/call",Map.of("name","sheetflow_dry_run","arguments",malformed))).at("/result/isError").asBoolean());
        var other=bearer(create(session,"cache-other","DESIGNER"));
        assertTrue(call(other,rpc("tools/call",Map.of("name","sheetflow_dry_run","arguments",args))).at("/result/isError").asBoolean());
        args.put("plan",p);
        assertFalse(remote(other,"dry_run",args).path("reusedSources").asBoolean());
        args.remove("referenceFile");
        args.put("sourceFiles",List.of(List.of(Map.of("name",file.get("name"),"base64",Base64.getEncoder().encodeToString(new byte[]{1,2,3})))));
        var invalid=remote(auth,"dry_run",args);
        assertFalse(invalid.path("ok").asBoolean());
        assertFalse(invalid.path("reusedSources").asBoolean());
        args.put("sourceFiles",List.of(List.of(Map.of("name","other.xlsx","base64",file.get("base64")))));
        assertFalse(remote(auth,"dry_run",args).path("reusedSources").asBoolean());
    }

    @Test void remoteCopyUsesIndependentOwnedFiles()throws Exception{
        var session=admin();
        String auth=bearer(session);
        String bound=PLAN.replaceFirst("\\{","{\"bindings\":[{\"sheet\":\"示例\",\"cell\":\"A2\",\"input\":\"订单\",\"field\":\"商品\",\"mode\":\"first\"}],");
        var original=call(auth,multipart(MCP+"sync-draft").file(file(session,"source0"))
                .file(file(session,"layout")).file(file(session,"reference"))
                .param("code","DEMO").param("title","原稿").param("plan",bound));
        var id=original.get("draftId").asText();
        var ref=Map.of("code","DEMO","draftId",id);
        var before=remote(auth,"get_draft",ref);
        var args=new HashMap<String,Object>();
        args.put("code","DEMO");args.put("title","另存");args.put("copyFromDraftId",id);
        args.put("plan",Map.of("baseRef",before.get("planRef")));
        var saved=remote(auth,"sync_draft",args);
        assertTrue(saved.path("verified").asBoolean());
        assertNotEquals(id,saved.get("draftId").asText());
        var copy=remote(auth,"get_draft",Map.of("code","DEMO","draftId",saved.get("draftId")));
        assertEquals("PRIVATE",copy.path("visibility").asText());
        for(var path:List.of("/files/sources/0/0","/files/layout","/files/reference")){
            assertTrue(copy.at(path+"/key").isTextual());
            assertNotEquals(before.at(path+"/key"),copy.at(path+"/key"));
            assertEquals(before.at(path+"/name"),copy.at(path+"/name"));
        }
        assertEquals(before.get("files"),remote(auth,"get_draft",ref).get("files"));
        args.put("draftId",id);
        assertTrue(call(auth,rpc("tools/call",Map.of("name","sheetflow_sync_draft","arguments",args))).at("/result/isError").asBoolean());
        args.remove("draftId");args.put("plan",json.readTree(bound));
        var other=bearer(create(session,"copy-other","DESIGNER"));
        assertTrue(call(other,rpc("tools/call",Map.of("name","sheetflow_sync_draft","arguments",args))).at("/result/isError").asBoolean());
    }
}
