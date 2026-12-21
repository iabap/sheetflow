package com.sheetflow;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.*;
import org.springframework.test.context.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class FlowFileStoreTest extends PlatformTest {
    static final Path ROOT=Path.of("target/test-workspace/"+UUID.randomUUID());
    @DynamicPropertySource static void root(DynamicPropertyRegistry registry){
        registry.add("sheetflow.data-root",ROOT::toString);
    }
    @Autowired FlowFileStore store;
    static final String URL="/api/flows/";
    String upload(MockHttpSession session,MockMultipartFile file)throws Exception{
        return ok(session,multipart(URL+"uploads").file(file).param("kind","source").param("code","DEMO"),null).get("id").asText();
    }
    String ids(String field,String id)throws Exception{return json.writeValueAsString(Map.of(field,List.of(id)));}
    @Test void reuseAndExpire()throws Exception{
        var session=admin();
        var input=file(session,"file");
        var id=upload(session,input);
        var files=ids("source0",id);
        var hint=ok(session,multipart(URL+"inspect").param("code","DEMO").param("uploadIds",ids("file",id)),null);
        assertTrue(hint.get(0).path("rowCount").asInt()>0);
        var trial=multipart(URL+"trial").param("code","DEMO").param("plan",PLAN).param("uploadIds",files);
        var first=ok(session,trial,null);
        assertTrue(first.hasNonNull("workbook"),first.path("error").asText());
        var path=ROOT.resolve("flow-uploads").resolve(id);
        assertTrue(Files.size(path.resolve("rows"))>0);
        var last=Files.getLastModifiedTime(path.resolve("rows"));
        assertEquals(first,ok(session,trial,null));
        assertEquals(last,Files.getLastModifiedTime(path.resolve("rows")));
        Files.write(path.resolve("rows"),new byte[0]);
        assertEquals(first,ok(session,trial,null));
        var w=ok(session,multipart(URL+"agent/workspace").param("code","DEMO").param("plan",PLAN).param("uploadIds",files),null);
        assertEquals(1,w.path("sourceCount").asInt());
        send(admin(),multipart(URL+"trial").param("code","DEMO").param("plan",PLAN).param("uploadIds",files),null)
                .andExpect(status().isGone()).andExpect(jsonPath("$.code").value("UPLOAD_EXPIRED"));
        var other=create(session,"otherfiles","DESIGNER");
        send(other,multipart(URL+"trial").param("code","DEMO").param("plan",PLAN).param("uploadIds",files),null)
                .andExpect(status().isGone());
        send(session,post("/api/subjects").param("code","OTHER").param("name","其他"),null).andExpect(status().isCreated());
        send(session,multipart(URL+"trial").param("code","OTHER").param("plan",PLAN).param("uploadIds",files),null)
                .andExpect(status().isGone());
        send(session,multipart(URL+"layout").param("code","DEMO").param("uploadIds",ids("layout",id)),null)
                .andExpect(status().isGone());
        send(session,multipart(URL+"trial").file(file(session,"source0")).param("code","DEMO").param("plan",PLAN).param("uploadIds",files),null)
                .andExpect(status().isBadRequest());
        store.expire(Instant.now().plusSeconds(1801));
        assertFalse(Files.exists(path));
        var before=db.queryForObject("SELECT COUNT(*) FROM flow_job",Integer.class);
        send(session,multipart(URL+"jobs").param("code","DEMO").param("plan",PLAN).param("uploadIds",files),null)
                .andExpect(status().isGone());
        assertEquals(before,db.queryForObject("SELECT COUNT(*) FROM flow_job",Integer.class));
    }
    @Test void savedTemplateAndBackgroundExportSurviveCacheExpiry()throws Exception{
        var session=admin();
        var operator=create(session,"fileoperator","OPERATOR");
        var source=file(session,"file");
        var files=ids("source0",upload(session,source));
        ok(session,multipart(URL+"save").param("code","DEMO").param("plan",PLAN)
                .param("name","复用").param("base","0").param("uploadIds",files),null);
        long template=db.queryForObject("SELECT id FROM flow_template WHERE name='复用'",Long.class);
        var runner=URL+"run/"+template+"/";
        var runnerFiles=ids("source0",upload(operator,source));
        var result=ok(operator,multipart(runner+"trial").param("code","DEMO").param("uploadIds",runnerFiles),null);
        assertTrue(result.hasNonNull("workbook"));
        var response=send(operator,multipart(runner+"jobs").param("code","DEMO").param("uploadIds",runnerFiles),null)
                .andExpect(status().isAccepted()).andReturn().getResponse();
        var id=json.readTree(response.getContentAsByteArray()).get("id").asText();
        store.expire(Instant.now().plusSeconds(1801));
        for(int i=0;i<100;i++){
            var job=ok(operator,get(URL+"jobs/"+id),null);
            if(job.path("status").asText().equals("COMPLETED"))return;
            assertNotEquals("FAILED",job.path("status").asText());
            Thread.sleep(50);
        }
        fail("job timeout");
    }
}
