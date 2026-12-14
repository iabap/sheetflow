package com.company.confirmation;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {WorkbenchController.class, LoginPage.class}, properties = "confirmation.local-trial.password=example-only-not-runtime-3F!")
@Import({SecurityConfig.class,PlatformDatabase.class})
@ActiveProfiles("local-trial")
class LocalTrialSecurityTest {
    @Autowired MockMvc mvc;
    @Autowired SecurityConfig.SubjectAccess access;
    @MockBean Workbench service;

    @Test void localFormRequiresCredentialsAndCsrf() throws Exception {
        mvc.perform(get("/login")).andExpect(status().isOk());
        mvc.perform(get("/api/profiles")).andExpect(status().isUnauthorized());
        mvc.perform(post("/login").param("username", "trial").param("password", "example-only-not-runtime-3F!"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/login").with(csrf()).param("username", "trial").param("password", "wrong"))
                .andExpect(redirectedUrl("/login?error"));
    }

    @Test void successfulLoginIsRestrictedToDemoAndKeepsCsrf() throws Exception {
        when(service.profiles(any())).thenAnswer(call -> {
            Authentication actor = call.getArgument(0);
            assertEquals("local:trial", access.actorId(actor));
            assertTrue(access.canOperate(actor, "DEMO"));
            assertTrue(access.canPublish(actor, "DEMO"));
            assertFalse(access.canOperate(actor, "OTHER"));
            return List.of();
        });
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/login").with(csrf())
                        .param("username", "trial").param("password", "example-only-not-runtime-3F!"))
                .andExpect(redirectedUrl("/")).andReturn().getRequest().getSession(false);
        assertNotNull(session);
        mvc.perform(get("/api/profiles").session(session)).andExpect(status().isOk());
        mvc.perform(post("/api/batches/ef076f4e-c62e-43f2-ab42-11024bb5173e/generate").session(session))
                .andExpect(status().isForbidden());
    }
}
