package com.company.confirmation;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@ActiveProfiles("local-trial")
@AutoConfigureMockMvc
@SpringBootTest(properties={"spring.flyway.enabled=false","confirmation.local-trial.password=example-only-not-runtime-3F!",
        "confirmation.data-root=target/test-workspace/${random.uuid}","logging.file.name=target/test-workspace/test.log"})
@Import(PlatformDatabase.class)
abstract class PlatformTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    static final String PASSWORD="example-only-not-runtime-3F!";
    static final String PLAN="""
            {"sources":[{"name":"订单","sheet":"示例","header":1}],"steps":[],"outputs":[{"sheet":"结果","input":"订单","columns":[]}]}
            """.strip();
    MockHttpSession login(String name,String password)throws Exception{
        return (MockHttpSession)mvc.perform(post("/login").with(csrf()).param("username",name).param("password",password))
                .andExpect(redirectedUrl("/")).andReturn().getRequest().getSession(false);
    }
    MockHttpSession admin()throws Exception{return login("trial",PASSWORD);}
    ResultActions send(MockHttpSession session,MockHttpServletRequestBuilder request,Object data)throws Exception{
        if(data!=null)request.contentType("application/json").content(json.writeValueAsBytes(data));
        return mvc.perform(request.session(session).with(csrf()));
    }
    JsonNode ok(MockHttpSession session,MockHttpServletRequestBuilder request,Object data)throws Exception{
        return json.readTree(send(session,request,data).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }
    MockHttpSession create(MockHttpSession admin,String name,String role)throws Exception{
        ok(admin,post("/api/users"),java.util.Map.of("username",name,"displayName",name,"role",role,"password",PASSWORD));
        return login(name,PASSWORD);
    }
    MockMultipartFile file(MockHttpSession admin,String name)throws Exception{
        var bytes=mvc.perform(get("/api/flows/example?code=DEMO&key=orders1").session(admin)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        return new MockMultipartFile(name,"订单.xlsx",TemplatePreviewApiTest.XLSX,bytes);
    }
}
