package com.sheetflow;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = LoginPage.class,
        properties = "sheetflow.local-trial.password=unused-trial-password")
@Import({SecurityConfig.class, ServerPasswordSecurityTest.AccountDatabase.class, ServerPasswordSecurityTest.Endpoints.class})
@ActiveProfiles("server-password")
class ServerPasswordSecurityTest {
    private static final String PASSWORD = "existing-account-test-only";
    private static final String HASH = new BCryptPasswordEncoder(4).encode(PASSWORD);

    @TestConfiguration
    static class AccountDatabase extends PlatformDatabase {
        @Bean @Override
        JdbcTemplate jdbcTemplate(DriverManagerDataSource source) {
            var db = super.jdbcTemplate(source);
            db.update("INSERT INTO app_user(username,display_name,password_hash,role) VALUES('site-admin','管理员',?,'ADMIN')", HASH);
            return db;
        }
    }

    @RestController
    @Profile("server-password")
    static class Endpoints {
        @Autowired SecurityConfig.SubjectAccess access;

        @GetMapping("/actuator/health") String health() { return "UP"; }

        @GetMapping("/api/test-admin") String admin(Authentication actor) {
            access.requireAdmin(actor);
            return access.actorId(actor);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;

    @Test void refusesPublicBackendInsecureCookiesAndMixedProfiles() {
        var env = new MockEnvironment().withProperty("server.address", "127.0.0.1")
                .withProperty("server.forward-headers-strategy", "framework")
                .withProperty("server.servlet.session.cookie.secure", "true")
                .withProperty("server.servlet.session.cookie.http-only", "true");
        var config = new SecurityConfig();
        assertNotNull(config.serverUsers(env, db));
        env.setProperty("server.address", "0.0.0.0");
        assertThrows(IllegalStateException.class, () -> config.serverUsers(env, db));
        env.setProperty("server.address", "127.0.0.1");
        env.setProperty("server.servlet.session.cookie.secure", "false");
        assertThrows(IllegalStateException.class, () -> config.serverUsers(env, db));
        env.setProperty("server.servlet.session.cookie.secure", "true");
        env.setActiveProfiles("local-trial", "server-password");
        assertThrows(IllegalStateException.class, () -> config.serverUsers(env, db));
    }

    @Test void onlyHealthIsAvailableOverPlainHttp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(content().string("UP"));
        mvc.perform(get("/actuator/health").secure(true)).andExpect(status().isNotFound());
        mvc.perform(get("/login")).andExpect(status().isForbidden());
        mvc.perform(get("/api/test-admin")).andExpect(status().isForbidden());
        mvc.perform(post("/login").with(csrf()).param("username", "site-admin").param("password", PASSWORD))
                .andExpect(status().isForbidden());
    }

    @Test void secureFormDoesNotAdvertiseOrBootstrapTrialAndRequiresCsrf() throws Exception {
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM app_user WHERE username='trial'", Integer.class));
        mvc.perform(get("/login").secure(true)).andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"username\"")))
                .andExpect(content().string(not(containsString("value=\"trial\""))))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
        mvc.perform(get("/api/test-admin").secure(true)).andExpect(status().isUnauthorized());
        mvc.perform(post("/login").secure(true).param("username", "site-admin").param("password", PASSWORD))
                .andExpect(status().isForbidden());
    }

    @Test void existingAdminKeepsPasswordAndLosesAccessWhenDisabled() throws Exception {
        assertEquals(HASH, db.queryForObject("SELECT password_hash FROM app_user WHERE username='site-admin'", String.class));
        var result = mvc.perform(post("/login").secure(true).with(csrf())
                        .param("username", "site-admin").param("password", PASSWORD))
                .andExpect(redirectedUrl("/")).andReturn();
        var session = (MockHttpSession) result.getRequest().getSession(false);
        assertNotNull(session);
        mvc.perform(get("/api/test-admin").secure(true).session(session))
                .andExpect(status().isOk()).andExpect(content().string("local:site-admin"));
        assertEquals(1, db.update("UPDATE app_user SET enabled=FALSE WHERE username='site-admin'"));
        mvc.perform(get("/api/test-admin").secure(true).session(session)).andExpect(status().isUnauthorized());
        assertTrue(session.isInvalid());
        mvc.perform(post("/login").secure(true).with(csrf()).param("username", "site-admin").param("password", PASSWORD))
                .andExpect(redirectedUrl("/login?error"));
    }
}
