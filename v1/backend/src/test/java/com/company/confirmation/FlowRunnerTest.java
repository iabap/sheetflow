package com.company.confirmation;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers=FlowController.class,properties="confirmation.group-claim=groups")
@Import(SecurityConfig.class)
class FlowRunnerTest {
    @Autowired MockMvc mvc;
    @MockBean JdbcTemplate db;
    @MockBean FlowAssistant assistant;
    @MockBean ClientRegistrationRepository clients;

    @Test void operatorCanBrowseButCannotDesign() throws Exception {
        var operator=oidcLogin().idToken(t->t.claim("groups",List.of("xzf:DEMO:operator")));
        mvc.perform(get("/api/flows/runnable").param("code","DEMO").with(operator)).andExpect(status().isOk());
        mvc.perform(get("/api/flows").param("code","DEMO").with(operator)).andExpect(status().isForbidden());
        mvc.perform(multipart("/api/flows/save").param("code","DEMO").param("plan","{}").param("name","test")
                .param("base","0").with(operator).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/flows/agent").param("code","DEMO").contentType("application/json").content("{}")
                .with(operator).with(csrf())).andExpect(status().isForbidden());
    }

    @Test void runnerRequiresMembershipAndCsrf() throws Exception {
        var publisher=oidcLogin().idToken(t->t.claim("groups",List.of("xzf:DEMO:publisher")));
        mvc.perform(get("/api/flows/runnable").param("code","DEMO").with(publisher)).andExpect(status().isOk());
        for(String path:List.of("/api/flows/runnable","/api/flows/run/1/layout"))
            mvc.perform(get(path).param("code","OTHER").with(publisher)).andExpect(status().isForbidden());
        for(String action:List.of("trial","export")){
            String path="/api/flows/run/1/"+action;
            mvc.perform(multipart(path).param("code","OTHER").with(publisher).with(csrf())).andExpect(status().isForbidden());
            mvc.perform(multipart(path).param("code","DEMO").with(publisher)).andExpect(status().isForbidden());
        }
    }
}
