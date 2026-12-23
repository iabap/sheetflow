package com.sheetflow;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AssistantTasksTest extends PlatformTest {
    @Test void taskSurvivesBrowserDetachAndEnforcesOwnership()throws Exception{
        var user=admin();
        var workspace=ok(user,multipart("/api/flows/agent/workspace").file(file(user,"source0"))
                .param("code","DEMO").param("plan",PLAN),null);
        String path="/api/flows/agent/tasks";
        var state=Map.of("workspaceId",workspace.path("workspaceId").asText(),"modelId",99999999);
        var task=ok(user,post(path+"?code=DEMO"),Map.of("state",state,"messages",List.of()));
        String url=path+"/"+task.path("id").asText()+"?code=DEMO";
        var result=ok(user,get(url),null);
        for(int i=0;i<100&&"running".equals(result.path("status").asText());i++){
            Thread.sleep(20);
            result=ok(user,get(url),null);
        }
        assertTrue(result.at("/state/proposal/message").asText().contains("停用"),result::toString);
        var other=create(user,"othertaskowner","DESIGNER");
        send(other,get(url),null).andExpect(status().isForbidden());
        String stored=db.queryForObject("SELECT snapshot FROM assistant_task WHERE id=?",String.class,task.path("id").asText());
        assertTrue(stored.startsWith("enc:v1:"));
    }
}
