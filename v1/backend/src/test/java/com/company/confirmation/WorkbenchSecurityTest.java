package com.company.confirmation;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = WorkbenchController.class, properties = "confirmation.group-claim=groups")
@Import(SecurityConfig.class)
class WorkbenchSecurityTest {
    @Autowired MockMvc mvc;
    @Autowired SecurityConfig.SubjectAccess access;
    @MockBean Workbench service;
    @MockBean ClientRegistrationRepository clients;

    @Test void anonymousCannotReadBusinessApi() throws Exception {
        mvc.perform(get("/api/profiles")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test void postWithoutCsrfIsRejectedBeforeService() throws Exception {
        mvc.perform(post("/api/batches/{id}/generate", UUID.randomUUID()).with(oidcLogin()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test void loggedInCanGetCsrfToken() throws Exception {
        mvc.perform(get("/api/csrf").with(oidcLogin())).andExpect(status().isOk())
                .andExpect(jsonPath("$.headerName").value("X-CSRF-TOKEN")).andExpect(jsonPath("$.token").isNotEmpty());
    }

    @Test void templateEndpointsRequireCsrfAndProfilePublisher() throws Exception {
        var f=new org.springframework.mock.web.MockMultipartFile("template","synthetic.xlsx","application/octet-stream",new byte[]{1});
        for(String action:List.of("validate","preview")) {
            var path="/api/schemes/template/"+action;
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path).file(f).param("profileId","42").with(oidcLogin())).andExpect(status().isForbidden());
            org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,"无发布权限"))
                    .when(service).requireTemplatePublisher(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.eq(42L));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path).file(f).param("profileId","42").with(oidcLogin()).with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())).andExpect(status().isForbidden());
        }
    }

    @Test void roleIsScopedToItsExactSubject() {
        var id = OidcIdToken.withTokenValue("test").subject("synthetic")
                .claim("groups", List.of("xzf:DEMO:operator", "xzf:OTHER:publisher")).build();
        var principal = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("OIDC_USER")), id);
        var user = new org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken(principal, principal.getAuthorities(), "company");
        org.junit.jupiter.api.Assertions.assertTrue(access.canOperate(user, "DEMO"));
        org.junit.jupiter.api.Assertions.assertFalse(access.canOperate(user, "OTHER"));
        org.junit.jupiter.api.Assertions.assertFalse(access.canPublish(user, "DEMO"));
        org.junit.jupiter.api.Assertions.assertTrue(access.canPublish(user, "OTHER"));
    }
}
