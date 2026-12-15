package com.sheetflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class PermissionHardeningTest extends PlatformTest {
    private static final String FLOWS="/api/flows", RUNNABLE=FLOWS+"/runnable?code=DEMO";
    private void audited(String... actions){
        var actual=db.queryForList("SELECT DISTINCT action_code FROM audit_event",String.class);
        for(String action:actions)assertTrue(actual.contains(action),action);
    }
    @Test void adminCannotDisableOrDemoteSelfEvenWithAnotherAdmin()throws Exception{
        var admin=admin();
        ok(admin,post("/api/users"),Map.of("username","backupAdmin","role","ADMIN","displayName","Backup",
                "allSubjects",false,"password",PASSWORD));
        assertTrue(db.queryForObject("SELECT all_subjects FROM app_user WHERE username='backupAdmin'",Boolean.class));
        long id=db.queryForObject("SELECT id FROM app_user WHERE username='trial'",Long.class);
        for(String role:List.of("DESIGNER","ADMIN"))
            send(admin,put("/api/users/"+id),Map.of("displayName","Admin","role",role,"enabled",!"ADMIN".equals(role)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("不能停用自己的管理员账号或降低自己的权限"));
        var secondAdminSession=login("trial",PASSWORD);
        ok(admin,put("/api/users/"+id),Map.of("displayName","系统管理员","role","ADMIN","enabled",true));
        assertEquals("系统管理员",ok(admin,get("/api/access"),null).at("/user/displayName").asText());
        send(secondAdminSession,get("/api/access"),null).andExpect(status().isUnauthorized());
    }
    @Test void mockAuthoritiesRespectPersistedScope()throws Exception{
        db.update("INSERT INTO app_user(username,display_name,password_hash,role,all_subjects) VALUES('scopedMock','Mock','unused','DESIGNER',FALSE)");
        var access=new SecurityConfig.SubjectAccess("groups",true,db);
        var authorities=org.springframework.security.core.authority.AuthorityUtils.createAuthorityList("ROLE_DESIGNER","sheetflow:DEMO:publisher");
        var restricted=new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("scopedMock",null,authorities);
        assertFalse(access.canPublish(restricted,"DEMO"));
        assertFalse(access.canOperate(restricted,"DEMO"));
        var mock=new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("unknownMock",null,authorities);
        assertTrue(access.canOperate(mock,"DEMO"));
    }
    @Test void currentBrowserSurvivesPasswordChangeAndOtherSessionsExpire()throws Exception{
        var admin=admin();
        var browser=create(admin,"secureOp","OPERATOR");
        var other=login("secureOp",PASSWORD);
        ok(browser,post("/api/users/me/password"),Map.of("currentPassword",PASSWORD,"newPassword","new-secret"));
        ok(browser,get("/api/access"),null);
        send(other,get("/api/access"),null).andExpect(status().isUnauthorized());
        long id=db.queryForObject("SELECT id FROM app_user WHERE username='secureOp'",Long.class);
        ok(admin,put("/api/users/"+id),Map.of("displayName","使用员","role","OPERATOR","enabled",true,"password","reset-secret"));
        send(browser,get("/api/access"),null).andExpect(status().isUnauthorized());
        login("secureOp","reset-secret");
        audited("USER_CREATE","USER_UPDATE","USER_PASSWORD_RESET","USER_PASSWORD_CHANGE");
        var result=ok(admin,get("/api/audit?q=secureOp&page=-1&size=500"),null);
        assertEquals(0,result.path("page").asInt());
        assertEquals(100,result.path("size").asInt());
        assertFalse(result.toString().contains("secret"));
        assertFalse(result.toString().contains(PASSWORD));
        assertEquals(1,ok(admin,get("/api/audit?action=USER_PASSWORD_CHANGE&q=secureOp"),null).path("total").asInt());
        for(String dates:List.of("from=bad","from=2026-01-02&to=2026-01-01"))
            send(admin,get("/api/audit?"+dates),null).andExpect(status().isBadRequest());
    }
    @Test void subjectScopeIsLiveAndBoundToSessionVersion()throws Exception{
        var admin=admin();
        var designer=create(admin,"scopedDesigner","DESIGNER");
        ok(admin,post("/api/users"),Map.of("username","scopedOp","displayName","Scoped","role","OPERATOR","password",PASSWORD,
                "allSubjects",false,"subjectCodes",List.of("DEMO")));
        var scoped=login("scopedOp",PASSWORD);
        for(String path:List.of("/api/subjects","/api/audit"))
            send(designer,get(path),null).andExpect(status().isForbidden());
        for(var user:List.of(designer,admin))
            send(user,post("/api/subjects?code=SECOND&name=Second"),null)
                    .andExpect(status().is(user==admin?201:403));
        send(scoped,get(FLOWS+"/runnable?code=SECOND"),null).andExpect(status().isForbidden());
        assertTrue(ok(designer,get("/api/access"),null).path("publishers").toString().contains("SECOND"));
        assertTrue(ok(admin,get("/api/subjects"),null).toString().contains("Second"));
        long id=db.queryForObject("SELECT id FROM app_user WHERE username='scopedDesigner'",Long.class);
        var data=new HashMap<String,Object>(Map.of("role","DESIGNER","displayName","Scoped","enabled",true,
                "allSubjects",false,"subjectCodes",List.of("SECOND")));
        ok(admin,put("/api/users/"+id),data);
        send(designer,get("/api/access"),null).andExpect(status().isUnauthorized());
        designer=login("scopedDesigner",PASSWORD);
        assertEquals("[\"SECOND\"]",ok(designer,get("/api/access"),null).path("publishers").toString());
        send(designer,get(RUNNABLE),null).andExpect(status().isForbidden());
        ok(designer,get(FLOWS+"?code=SECOND"),null);
        for(var row:ok(admin,get("/api/users"),null))if(row.path("id").asLong()==id){
            assertFalse(row.path("allSubjects").asBoolean());
            assertEquals("SECOND",row.at("/subjectCodes/0").asText());
        }
        data.put("subjectCodes",List.of("BAD"));
        send(admin,put("/api/users/"+id),data).andExpect(status().isBadRequest());
        audited("SUBJECT_CREATE");
    }
    private MockHttpServletRequestBuilder save(String base,String visibility)throws Exception{
        return multipart(FLOWS+"/save").file(file(admin(),"source0")).param("code","DEMO").param("name","协作")
                .param("base",base).param("visibility",visibility).param("changeNote","修订").param("plan",PLAN);
    }
    @Test void ownershipAndFamilyGrants()throws Exception{
        var admin=admin();
        var owner=create(admin,"familyOwner","DESIGNER");
        var editor=create(admin,"familyEditor","DESIGNER");
        var op=create(admin,"familyOp","OPERATOR");
        ok(owner,save("0","SHARED"),null);
        var row=ok(editor,get(FLOWS+"?code=DEMO"),null).get(0);
        assertEquals("familyOwner",row.path("ownerBy").asText());
        assertFalse(row.path("canEdit").asBoolean());
        assertFalse(row.path("canManage").asBoolean());
        String path=FLOWS+"/"+row.path("id").asLong(), grants=path+"/grants?code=DEMO";
        send(editor,save("1","SHARED"),null).andExpect(status().isForbidden());
        send(editor,post(path+"/rollback?code=DEMO"),null).andExpect(status().isForbidden());
        ok(editor,post(path+"/clone?code=DEMO"),Map.of("name","私有副本","visibility","PRIVATE"));
        assertEquals("familyEditor",db.queryForObject("SELECT owner_by FROM flow_template WHERE name='私有副本'",String.class));
        var use=Map.of("username","familyOp","permission","USE");
        var edit=Map.of("username","familyEditor","permission","EDIT");
        for(var bad:List.of(Map.of("username","familyOp","permission","EDIT"),Map.of("username","missing","permission","USE"),
                Map.of("username","familyEditor","permission","OWNER")))
            send(owner,put(grants),Map.of("visibility","RESTRICTED","grants",List.of(bad))).andExpect(status().isBadRequest());
        var body=Map.of("visibility","RESTRICTED","grants",List.of(use,edit));
        ok(owner,put(grants),body);
        assertEquals(2,ok(admin,get(grants),null).path("grants").size());
        assertTrue(ok(op,get(RUNNABLE),null).toString().contains("协作"));
        for(var template:ok(editor,get(RUNNABLE),null))if(template.path("name").asText().equals("协作")){
            assertTrue(template.get("canEdit").asBoolean());
            assertFalse(template.get("canManage").asBoolean());
        }
        for(var request:List.of(get(grants),put(grants),post(path+"/archive?code=DEMO"),delete(path+"?code=DEMO")))
            send(editor,request,body).andExpect(status().isForbidden());
        send(editor,save("1","PRIVATE"),null).andExpect(status().isForbidden());
        ok(editor,save("1","RESTRICTED"),null);
        ok(editor,post(path+"/rollback?code=DEMO"),null);
        assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM flow_template WHERE name='协作' AND owner_by='familyOwner'",Integer.class));
        ok(owner,put(grants),Map.of("visibility","PRIVATE","grants",List.of(edit)));
        for(var template:ok(editor,get(RUNNABLE),null))assertNotEquals("协作",template.path("name").asText());
        send(editor,post(path+"/rollback?code=DEMO"),null).andExpect(status().isForbidden());
        ok(owner,put(grants),Map.of("visibility","RESTRICTED","grants",List.of(use)));
        send(editor,post(path+"/clone?code=DEMO"),Map.of("name","不可见")).andExpect(status().isForbidden());
        ok(owner,put(grants),body);
        ok(owner,post(path+"/archive?code=DEMO"),null);
        assertFalse(ok(op,get(RUNNABLE+"&includeArchived=true"),null).toString().contains("协作"));
        send(op,get(path+"/diff?code=DEMO&compareTo="+row.path("id").asLong()),null).andExpect(status().isForbidden());
        send(op,get(FLOWS+"/run/"+row.path("id").asLong()+"/layout?code=DEMO"),null).andExpect(status().isBadRequest());
        ok(owner,post(path+"/archive?code=DEMO&archived=false"),null);
        ok(owner,delete(path+"?code=DEMO"),null);
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM flow_template_grant WHERE template_name='协作'",Integer.class));
        audited("TEMPLATE_SAVE","TEMPLATE_CLONE","TEMPLATE_ROLLBACK","TEMPLATE_ARCHIVE","TEMPLATE_RESTORE","TEMPLATE_DELETE","TEMPLATE_GRANT_UPDATE");
    }
    @Test void adminSettingsAndSerialReferences()throws Exception{
        var admin=admin();
        var designer=create(admin,"settingsDesigner","DESIGNER");
        assertFalse(ok(designer,get("/api/access"),null).path("manageSettings").asBoolean());
        for(var request:List.of(post("/api/models"),put("/api/models/1"),delete("/api/models/1"),post("/api/models/1/test"),
                get("/api/models/ollama/tags"),post("/api/serials"),put("/api/serials/1"),delete("/api/serials/1")))
            send(designer,request,Map.of()).andExpect(status().isForbidden());
        for(var model:ok(designer,get("/api/models?all=true"),null)){
            assertEquals("",model.get("baseUrl").asText());
            assertEquals("",model.get("createdBy").asText());
            assertTrue(model.get("enabled").asBoolean());
        }
        var rule=Map.of("code","GUARD","name","编号","rangeStart",1,"rangeEnd",9,"padWidth",2);
        String url="/api/serials/"+ok(admin,post("/api/serials"),rule).get("id").asLong();
        ok(admin,put(url),rule);
        db.update("INSERT INTO flow_template(subject_id,name,revision,created_by,definition) VALUES(1,'Guard',1,'trial',?)",
                PLAN.replace("\"steps\"","\"serialRule\":\"GUARD\",\"steps\""));
        send(admin,delete(url),null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("仍有在用模板引用该流水号规则，无法删除或更改编码"));
        var renamed=new HashMap<String,Object>(rule);
        renamed.put("code","GUARD_NEW");
        send(admin,put(url),renamed).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("仍有在用模板引用该流水号规则，无法删除或更改编码"));
        db.update("INSERT INTO flow_template(subject_id,name,revision,created_by,definition) VALUES(1,'Guard',2,'trial',?)",PLAN);
        ok(admin,delete(url),null);
        audited("SERIAL_CREATE","SERIAL_UPDATE","SERIAL_DELETE");
        new AuditService(db,new SecurityConfig.SubjectAccess("groups",true,db))
                .record(null,null,"TEST_CLAMP","X".repeat(120),null);
        assertEquals(80,db.queryForObject("SELECT CHAR_LENGTH(object_id) FROM audit_event WHERE action_code='TEST_CLAMP'",Integer.class));
    }
}
