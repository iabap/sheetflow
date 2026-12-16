package com.sheetflow;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Transactional
class AgentWorkspaceApiTest extends PlatformTest {
    @Test void ownerPublisherOnly()throws Exception{
        var admin=admin();
        var designer=create(admin,"wsdesigner","DESIGNER");
        var operator=create(admin,"wsoperator","OPERATOR");
        String url="/api/flows/agent/workspace";
        var source=file(admin,"source0");
        var ref=new MockMultipartFile("reference","秘密文件.xlsx",TemplatePreviewApiTest.XLSX,ReferenceComparatorTest.book(1,4,true));
        send(operator,multipart(url).file(source).param("code","DEMO").param("plan",PLAN),null).andExpect(status().isForbidden());
        var response=ok(admin,multipart(url).file(source).file(ref).param("code","DEMO").param("plan",PLAN),null);
        ReferenceComparatorTest.safe(response.toString());
        assertEquals(1,response.get("referenceFiles").asInt());
        String id=response.get("workspaceId").asText();
        var body=Map.of("state",Map.of("workspaceId",id));
        send(designer,post("/api/flows/agent?code=DEMO"),body).andExpect(status().isForbidden());
        send(designer,delete(url+"/"+id),null).andExpect(status().isForbidden());
        send(admin,delete(url+"/"+id),null).andExpect(status().isNoContent());
        send(admin,post("/api/flows/agent?code=DEMO"),body).andExpect(status().isForbidden());
    }
}
