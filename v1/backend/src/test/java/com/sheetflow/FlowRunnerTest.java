package com.sheetflow;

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

@WebMvcTest(controllers=FlowController.class,properties="sheetflow.group-claim=groups")
@Import({SecurityConfig.class,AuditService.class})
class FlowRunnerTest {
    @Autowired MockMvc mvc;
    @MockBean JdbcTemplate db;
    @MockBean FlowAssistant assistant;
    @MockBean FlowDraftService drafts;
    @MockBean SerialService serials;
    @MockBean FlowRunService runs;
    @MockBean FlowJobService jobs;
    @MockBean ClientRegistrationRepository clients;

    @Test void operatorCanBrowseButCannotDesign() throws Exception {
        var operator=oidcLogin().idToken(t->t.claim("groups",List.of("sheetflow:DEMO:operator")));
        mvc.perform(get("/api/flows/runnable").param("code","DEMO").with(operator)).andExpect(status().isOk());
        mvc.perform(get("/api/flows").param("code","DEMO").with(operator)).andExpect(status().isForbidden());
        mvc.perform(multipart("/api/flows/save").param("code","DEMO").param("plan","{}").param("name","test")
                .param("base","0").with(operator).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/flows/agent").param("code","DEMO").contentType("application/json").content("{}")
                .with(operator).with(csrf())).andExpect(status().isForbidden());
    }

    @Test void runnerRequiresMembershipAndCsrf() throws Exception {
        var publisher=oidcLogin().idToken(t->t.claim("groups",List.of("sheetflow:DEMO:publisher")));
        mvc.perform(get("/api/flows/runnable").param("code","DEMO").with(publisher)).andExpect(status().isOk());
        for(String path:List.of("/api/flows/runnable","/api/flows/run/1/layout"))
            mvc.perform(get(path).param("code","OTHER").with(publisher)).andExpect(status().isForbidden());
        for(String action:List.of("trial","export","diagnose","diagnose/export","jobs")){
            String path="/api/flows/run/1/"+action;
            mvc.perform(multipart(path).param("code","OTHER").with(publisher).with(csrf())).andExpect(status().isForbidden());
            mvc.perform(multipart(path).param("code","DEMO").with(publisher)).andExpect(status().isForbidden());
        }
    }

    @Test void runtimeJsonRejectsCoercionUnknownKeysAndOutOfRangeValues()throws Exception{
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var plan=mapper.readValue(FlowDiagnoseTest.GROUP,com.sheetflow.excel.FlowEngine.Plan.class);
        for(String bad:List.of("null","[]","{","{}{}"," ".repeat(16001),"{} null","{\"layout\":{}}",
                "{\"cleanNumbers\":\"false\"}","{\"sources\":null}","{\"cleanNumbers\":true,\"cleanNumbers\":false}",
                "{\"sources\":{\"其他\":{}}}","{\"sources\":{\"账本\":{\"header\":1.1}}}",
                "{\"sources\":{\"账本\":{\"header\":\"1\"}}}", "{\"sources\":{\"账本\":{\"header\":101}}}",
                "{\"sources\":{\"账本\":{\"header\":0}}}","{\"sources\":{\"账本\":{\"other\":1}}}",
                "{\"sources\":{\"账本\":{\"aliases\":{\"字段\":2}}}}","{\"sources\":{\"账本\":{\"aliases\":{\"字段\":\"a\\nb\"}}}}"))
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,()->
                    com.sheetflow.excel.RuntimeOverrides.parse(mapper,bad,plan));
    }

    @Test void validatesGroupExclusionsBeforeDeduplicationAndPermitsLargeLists()throws Exception{
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        for(var bad:List.of("null","false","{}","[null]","[1]","[\"\"]","[\"a\\nb\"]",
                "[\""+"a".repeat(121)+"\"]",mapper.writeValueAsString(java.util.Collections.nCopies(2001,"a"))))
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,()->
                    com.sheetflow.excel.RuntimeOverrides.parse(mapper,"{\"excludeGroups\":"+bad+"}",null));
        var keys=java.util.stream.IntStream.range(0,2000).mapToObj(i->"a".repeat(116)+i).toList();
        var parsed=com.sheetflow.excel.RuntimeOverrides.parse(mapper,
                mapper.writeValueAsString(java.util.Map.of("excludeGroups",keys)),null);
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.copyOf(keys),parsed.excludeGroups());
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,parsed.excludeGroups()::clear);
    }
}
