package com.sheetflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MaskingSettingsTest extends PlatformTest {
    private static final String URL="/api/me/masking";
    @Autowired MaskingSettings masking;

    @Test void authenticatedAccountOwnsTheRulesAndUpdatesRequireCsrf()throws Exception{
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        var operator=create(admin(),"mask-owner","OPERATOR");
        mvc.perform(put(URL).session(operator).contentType("application/json").content("{\"terms\":[]}"))
                .andExpect(status().isForbidden());
        var first=send(operator,get(URL),null).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control",org.hamcrest.Matchers.containsString("no-store")));
        assertTrue(json.readTree(first.andReturn().getResponse().getContentAsByteArray()).path("terms").isEmpty());
        var data=Map.of("terms",List.of("  私有客户  ","私有客户","$.*\\+","南🧡","甲乙 \"编码\""));
        var expected=List.of("私有客户","$.*\\+","南🧡","甲乙 \"编码\"");
        var saved=send(operator,put(URL),data).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control",org.hamcrest.Matchers.containsString("no-store")))
                .andReturn().getResponse();
        assertEquals(json.valueToTree(expected),json.readTree(saved.getContentAsByteArray()).get("terms"));
        assertEquals(expected,masking.terms("local:mask-owner"));
        assertEquals(json.valueToTree(expected),ok(operator,get(URL),null).get("terms"));
        assertTrue(masking.terms("local:MASK-OWNER").isEmpty());
        mvc.perform(get(URL).with(user("MASK-OWNER"))).andExpect(status().isOk()).andExpect(jsonPath("$.terms").isEmpty());
        var stored=db.queryForObject("SELECT encrypted_terms FROM user_masking WHERE owner_name=?",String.class,
                "local:mask-owner".getBytes(StandardCharsets.UTF_8));
        assertTrue(stored.startsWith("enc:v1:"));
        for(String term:expected)assertFalse(stored.contains(term));
        var second=Map.of("terms",List.of("另一个词"));
        ok(operator,put(URL),second);
        assertEquals(second.get("terms"),masking.terms("local:mask-owner"));
        ok(operator,put(URL),Map.of("terms",List.of()));
        assertTrue(masking.terms("local:mask-owner").isEmpty());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM user_masking WHERE owner_name=?",Integer.class,
                "local:mask-owner".getBytes(StandardCharsets.UTF_8)));
    }

    @Test void oidcUsesStableSubjectInsteadOfAChangeableDisplayLogin()throws Exception{
        var api=MockMvcBuilders.standaloneSetup(new MaskingController(masking,new SecurityConfig.SubjectAccess("groups",false))).build();
        var token=OidcIdToken.withTokenValue("synthetic").subject("Example-Subject").claim("preferred_username","login-alias").build();
        var principal=new DefaultOidcUser(List.of(),token,"preferred_username");
        var actor=new OAuth2AuthenticationToken(principal,principal.getAuthorities(),"company");
        assertEquals("login-alias",actor.getName());
        api.perform(put(URL).principal(actor).contentType("application/json").content("{\"terms\":[\"合成字段\"]}"))
                .andExpect(status().isOk());
        assertEquals(List.of("合成字段"),masking.terms("Example-Subject"));
        assertTrue(masking.terms("login-alias").isEmpty());
        assertTrue(masking.terms("example-subject").isEmpty());
        assertTrue(masking.terms("local:Example-Subject").isEmpty());
    }

    @Test void invalidOrCrossAccountWritesLeaveThePriorListAlone()throws Exception{
        var session=create(admin(),"mask-validate","DESIGNER");
        String hidden="不可回显";
        var accepted=List.of("🧡".repeat(100),hidden);
        ok(session,put(URL),Map.of("terms",accepted));
        for(Object invalid:List.of(Map.of("terms",List.of(hidden),"username","mask-owner"),Map.of("terms",hidden),
                Map.of("terms",List.of(123)),Map.of("terms",List.of(" \n"+hidden)),
                Map.of("terms",List.of(hidden+"\r另一行")),Map.of("terms",List.of(hidden+"\u2028")),
                Map.of("terms",List.of("一")),Map.of("terms",List.of(hidden.repeat(26))),
                Map.of("terms",Collections.nCopies(101,hidden)),Map.of("names",List.of(hidden)))){
            send(session,put(URL),invalid).andExpect(status().isBadRequest())
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(hidden))));
        }
        send(session,get(URL).param("username","mask-owner"),null).andExpect(status().isBadRequest());
        send(session,put(URL).param("username","mask-owner"),Map.of("terms",List.of())).andExpect(status().isBadRequest());
        assertEquals(accepted,masking.terms("local:mask-validate"));
    }

    @Test void corruptOrMisassignedDataNeverSilentlyDisablesMasking()throws Exception{
        var account="local:mask-invalid";
        var id=account.getBytes(StandardCharsets.UTF_8);
        var term="私有规则";
        masking.replace(account,json.valueToTree(List.of(term)));
        var encrypted=db.queryForObject("SELECT encrypted_terms FROM user_masking WHERE owner_name=?",String.class,id);
        db.update("INSERT INTO user_masking(owner_name,encrypted_terms) VALUES(?,?)",
                "local:mask-foreign".getBytes(StandardCharsets.UTF_8),encrypted);
        assertThrows(IllegalStateException.class,()->masking.terms("local:mask-foreign"));
        for(String bad:List.of("enc:v1:corrupt","{\"owner\":\"local:mask-invalid\",\"terms\":[\"私有规则\"]}","")){
            db.update("UPDATE user_masking SET encrypted_terms=? WHERE owner_name=?",bad,id);
            assertThrows(IllegalStateException.class,()->masking.terms(account));
            mvc.perform(get(URL).with(user("mask-invalid"))).andExpect(status().isServiceUnavailable())
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(term))));
        }
        masking.replace(account,json.createArrayNode());
        masking.replace("local:mask-foreign",json.createArrayNode());
        assertTrue(masking.terms(account).isEmpty());
    }
}
