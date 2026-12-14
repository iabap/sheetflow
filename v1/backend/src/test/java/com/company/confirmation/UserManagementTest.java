package com.company.confirmation;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.util.Map;
import org.junit.jupiter.api.Test;

class UserManagementTest extends PlatformTest {
    @Test
    @org.springframework.transaction.annotation.Transactional
    void startupSyncStopsAfterPersonalPasswordChange()throws Exception{
        var env=new org.springframework.mock.env.MockEnvironment().withProperty("server.address","127.0.0.1")
                .withProperty("server.forward-headers-strategy","none");
        var config=new SecurityConfig();
        var encoder=config.passwordEncoder();
        config.trialUser(env,encoder,db,"new-environment-password");
        var session=login("trial","new-environment-password");
        ok(session,post("/api/users/me/password"),Map.of("currentPassword","new-environment-password","newPassword","personal-password"));
        config.trialUser(env,encoder,db,PASSWORD);
        login("trial","personal-password");
    }

    @Test void rolesPasswordsAndLastAdmin() throws Exception {
        var admin=admin();
        assertTrue(ok(admin,get("/api/access"),null).path("isAdmin").asBoolean());
        var designer=create(admin,"design","DESIGNER");
        var operator=create(admin,"operator","OPERATOR");
        assertFalse(ok(admin,get("/api/users"),null).toString().contains("password"));
        assertEquals("DEMO",ok(designer,get("/api/access"),null).at("/publishers/0").asText());
        assertEquals(0,ok(operator,get("/api/access"),null).path("publishers").size());
        send(designer,get("/api/users"),null).andExpect(status().isForbidden());
        send(operator,get("/api/users"),null).andExpect(status().isForbidden());
        send(operator,post("/api/models"),Map.of()).andExpect(status().isForbidden());
        send(operator,multipart("/api/flows/save").param("base","0").param("code","DEMO").param("name","X").param("plan",PLAN),null)
                .andExpect(status().isForbidden());
        for(String role:new String[]{"ADMIN","DESIGNER"})
            send(admin,put("/api/users/1"),Map.of("role",role,"displayName","trial","enabled",!role.equals("ADMIN"))).andExpect(status().isBadRequest());
        var url="/api/users/me/password";
        send(operator,post(url),Map.of("currentPassword","wrong","newPassword","changed-123")).andExpect(status().isBadRequest());
        ok(operator,post(url),Map.of("currentPassword",PASSWORD,"newPassword","changed-123"));
        var changed=login("operator","changed-123");
        long id=db.queryForObject("SELECT id FROM app_user WHERE username='operator'",Long.class);
        ok(admin,put("/api/users/"+id),Map.of("displayName","XX","role","OPERATOR","enabled",false));
        send(changed,get("/api/access"),null).andExpect(status().isUnauthorized());
    }
}
