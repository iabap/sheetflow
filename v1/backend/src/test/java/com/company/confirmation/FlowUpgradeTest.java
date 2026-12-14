package com.company.confirmation;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class FlowUpgradeTest extends PlatformTest {
    private MockHttpServletRequestBuilder save(MockHttpSession actor,String base)throws Exception{
        return multipart("/api/flows/save").file(file(actor,"source0")).param("code","DEMO")
                .param("plan",PLAN).param("name","版本测试").param("base",base);
    }
    @Test void initialAndUpgradeHistory() throws Exception {
        var actor=admin();
        assertEquals(1,ok(actor,save(actor,"0").param("description","  对账  "),null).path("revision").asInt());
        send(actor,save(actor,"1").param("changeNote","  "),null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("方案升版时请填写本次变更说明"));
        assertEquals(2,ok(actor,save(actor,"1").param("changeNote"," 增加核对 "),null).path("revision").asInt());
        for(String path:new String[]{"/api/flows","/api/flows/runnable"}){
            var rows=ok(actor,get(path).param("code","DEMO"),null);
            var notes=new java.util.ArrayList<String>();
            for(var row:rows)if("版本测试".equals(row.path("name").asText())){
                assertEquals("对账",row.path("description").asText());
                notes.add(row.path("revision").asText()+row.path("changeNote").asText());
            }
            assertEquals(java.util.List.of("2增加核对","1初始版本"),notes);
        }
    }
    @Test void validatesLengthsAndAllowsCustomFirstNote()throws Exception{
        var actor=admin();
        send(actor,save(actor,"0").param("changeNote","字".repeat(501)),null).andExpect(status().isBadRequest());
        send(actor,save(actor,"0").param("description","字".repeat(401)),null).andExpect(status().isBadRequest());
        ok(actor,save(actor,"0").param("changeNote","首次发布"),null);
        assertEquals("首次发布",db.queryForObject("SELECT change_note FROM flow_template WHERE name='版本测试'",String.class));
    }
}
