package com.sheetflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.*;
import org.springframework.test.context.*;
import org.springframework.transaction.annotation.Transactional;

@TestPropertySource(properties="sheetflow.model.allow-private-network=true")
class FlowDraftAndSummaryTest extends PlatformTest {
    static final Path ROOT=Path.of("target/test-workspace/"+UUID.randomUUID());
    static final String URL="/api/flows/drafts", SUMMARY="/api/flows/summarize";
    @DynamicPropertySource static void root(DynamicPropertyRegistry registry){
        registry.add("sheetflow.data-root",ROOT::toString);
    }
    @Autowired FlowDraftService service;

    @Test void filesSurviveInitAndOnlyOwnerMayRetainFetchOrDelete()throws Exception{
        var actor=admin();
        db.update("INSERT INTO subject(code) VALUES('DRAFT_ALT')");
        var other=create(actor,"draft-designer","DESIGNER");
        var operator=create(actor,"draft-operator","OPERATOR");
        var source=file(actor,"source0");
        var chat="{\"chat\":{\"modelId\":2},\"ui\":{\"section\":\"outputs\"}}";
        var created=ok(actor,multipart(URL).file(source).file(file(actor,"layout")).file(file(actor,"reference"))
                .param("code","DEMO").param("plan",PLAN).param("assistantOpen","true").param("title","调试")
                .param("chat",chat).param("description","简介").param("baseRevision","2").param("baseTemplateId","9"),null);
        var id=created.get("id").asText();
        var dir=ROOT.resolve("flow-drafts").resolve(id);
        var key=created.at("/files/sources/0/0/key").asText();
        var layout=dir.resolve(created.at("/files/layout/key").asText());
        assertTrue(Files.exists(layout));
        assertArrayEquals(source.getBytes(),Files.readAllBytes(dir.resolve(key)));
        service.init();
        var url=URL+"/"+id;
        var inspect="/api/flows/inspect";
        String refs="{\"file\":[\"draft:"+key+"\"]}";
        ok(actor,multipart(inspect).param("code","DEMO").param("draftSourceId",id).param("uploadIds",refs),null);
        send(other,multipart(inspect).param("code","DEMO").param("draftSourceId",id).param("uploadIds",refs),null)
                .andExpect(status().isForbidden());
        send(actor,multipart(inspect).param("code","DRAFT_ALT").param("draftSourceId",id).param("uploadIds",refs),null)
                .andExpect(status().isForbidden());
        send(actor,multipart(inspect).param("code","DEMO").param("draftSourceId",id)
                .param("uploadIds",refs.replace(key,created.at("/files/layout/key").asText())),null)
                .andExpect(status().isBadRequest());
        var item=ok(actor,get(URL+"?code=DEMO"),null).get(0);
        assertEquals(id,item.path("id").asText());
        assertTrue(item.path("hasReference").asBoolean()&&item.path("hasLayout").asBoolean());
        assertEquals("订单",item.at("/sourceNames/0").asText());
        assertEquals(1,item.path("fileCount").asInt());
        assertFalse(item.has("plan")||item.has("chat"));
        var full=ok(actor,get(url+"?code=DEMO"),null);
        assertEquals(json.readTree(chat),full.get("chat"));
        assertEquals(json.readTree(PLAN),full.get("plan"));
        assertEquals(9,full.path("baseTemplateId").asLong());
        assertTrue(full.path("assistantOpen").asBoolean());
        String download=url+"/files/"+key+"?code=DEMO";
        send(actor,get(download),null).andExpect(status().isOk()).andExpect(content().bytes(source.getBytes()))
                .andExpect(header().string("Cache-Control","no-store")).andExpect(header().exists("Content-Disposition"));
        assertTrue(ok(other,get(URL+"?code=DEMO"),null).isEmpty());
        assertTrue(ok(actor,get(URL+"?code=DRAFT_ALT"),null).isEmpty());
        send(actor,get(url+"?code=DRAFT_ALT"),null).andExpect(status().isForbidden());
        send(actor,delete(url+"?code=DRAFT_ALT"),null).andExpect(status().isForbidden());
        send(other,multipart("/api/flows/save").file(source).param("code","DEMO").param("plan",PLAN)
                .param("draftId",id).param("name","越权发布").param("base","0"),null).andExpect(status().isForbidden());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM flow_template WHERE name='越权发布'",Integer.class));
        for(var denied:List.of(other,operator)){
            send(denied,get(url+"?code=DEMO"),null).andExpect(status().isForbidden());
            send(denied,get(download),null).andExpect(status().isForbidden());
            send(denied,multipart(url).param("code","DEMO").param("plan",PLAN),null).andExpect(status().isForbidden());
            send(denied,delete(url+"?code=DEMO"),null).andExpect(status().isForbidden());
        }
        send(operator,get(URL+"?code=DEMO"),null).andExpect(status().isForbidden());
        send(operator,multipart(URL).param("code","DEMO").param("plan",PLAN),null).andExpect(status().isForbidden());
        send(operator,post(SUMMARY),Map.of("code","DEMO","plan",PLAN)).andExpect(status().isForbidden());
        for(String bad:List.of("..hidden","bad-key",UUID.randomUUID().toString()))
            send(actor,get(url+"/files/"+bad+"?code=DEMO"),null).andExpect(status().isBadRequest());
        send(actor,get(URL+"/..hidden?code=DEMO"),null).andExpect(status().isBadRequest());
        send(actor,multipart(url).param("code","DEMO").param("plan",PLAN)
                .param("retainFiles","{\"sources\":[[\"../../escape\"]]}"),null).andExpect(status().isBadRequest());
        send(actor,multipart(url).param("code","DEMO").param("plan",PLAN)
                .param("retainFiles","{\"sources\":[[\""+UUID.randomUUID()+"\"]]}"),null).andExpect(status().isBadRequest());
        var updated=ok(actor,multipart(url).file(source).param("code","DEMO").param("plan",PLAN).param("title","更新")
                .param("retainFiles","{\"sources\":[[null,\""+key+"\"]]}"),null);
        assertEquals(key,updated.at("/files/sources/0/1/key").asText());
        assertNotEquals(key,updated.at("/files/sources/0/0/key").asText());
        assertFalse(Files.exists(layout));
        assertTrue(Files.exists(dir.resolve(key)));
        assertEquals("更新",ok(actor,get(url+"?code=DEMO"),null).path("title").asText());
        send(actor,delete(url+"?code=DEMO"),null).andExpect(status().isNoContent());
        assertFalse(Files.exists(dir));
        assertTrue(ok(actor,get(URL+"?code=DEMO"),null).isEmpty());
    }
    @Test void temporaryHandlesAndAtomicPublication()throws Exception{
        var actor=admin();
        String handle=ok(actor,multipart("/api/flows/uploads").file(file(actor,"file"))
                .param("code","DEMO").param("kind","source"),null).path("id").asText();
        String ids=json.writeValueAsString(Map.of("source0",List.of(handle)));
        send(actor,multipart(URL).param("code","DEMO").param("plan",PLAN)
                .param("uploadIds",ids.replace(handle,UUID.randomUUID().toString())),null)
                .andExpect(status().isGone()).andExpect(jsonPath("$.code").value("UPLOAD_EXPIRED"));
        var draft=ok(actor,multipart(URL).param("code","DEMO").param("plan",PLAN).param("uploadIds",ids),null);
        String id=draft.path("id").asText();
        var dir=ROOT.resolve("flow-drafts").resolve(id);
        assertTrue(Files.exists(dir.resolve(draft.at("/files/sources/0/0/key").asText())));
        send(actor,multipart("/api/flows/save").param("code","DEMO").param("plan",PLAN).param("name","发布草稿")
                .param("draftId",id).param("base","0"),null).andExpect(status().isBadRequest());
        assertTrue(Files.exists(dir));
        ok(actor,multipart("/api/flows/save").param("code","DEMO").param("plan",PLAN).param("name","发布草稿")
                .param("draftId",id).param("base","0").param("uploadIds",ids),null);
        assertFalse(Files.exists(dir));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM flow_draft WHERE id=?",Integer.class,id));
    }
    @Test void limitsAndFailedUpdateLeaveOriginalIntact()throws Exception{
        var actor=admin();
        for(var entry:Map.of("visibility","PUBLIC","title","x".repeat(81),"description","x".repeat(401),
                "chat"," ".repeat(262144)+"{}","plan",PLAN+" ".repeat(32000)).entrySet()){
            var req=multipart(URL).param("code","DEMO").param(entry.getKey(),entry.getValue());
            if(!entry.getKey().equals("plan"))req.param("plan",PLAN);
            send(actor,req,null).andExpect(status().isBadRequest());
        }
        var first=ok(actor,multipart(URL).file(file(actor,"source0")).param("code","DEMO").param("plan",PLAN),null);
        var id=first.get("id").asText();
        send(actor,multipart(URL+"/"+id).file(file(actor,"source0"))
                .file(new MockMultipartFile("layout","bad.csv","text/csv",new byte[]{1}))
                .param("code","DEMO").param("plan",PLAN),null).andExpect(status().isBadRequest());
        try(var files=Files.list(ROOT.resolve("flow-drafts").resolve(id))){assertEquals(1,files.count());}
        assertEquals(first.get("files"),ok(actor,get(URL+"/"+id+"?code=DEMO"),null).get("files"));
        var ids=new ArrayList<>(List.of(id));
        for(int i=1;i<20;i++)ids.add(ok(actor,multipart(URL).param("code","DEMO").param("plan",PLAN),null).get("id").asText());
        send(actor,multipart(URL).param("code","DEMO").param("plan",PLAN),null).andExpect(status().isBadRequest());
        for(String draft:ids)send(actor,delete(URL+"/"+draft+"?code=DEMO"),null).andExpect(status().isNoContent());
    }
    @Test @Transactional void maskedPlanOnlyAndLocalFallback()throws Exception{
        var actor=admin();
        db.update("UPDATE ai_model_config SET enabled=FALSE");
        var plan=PLAN.replace("订单","私密订单").replaceFirst("\\{","{\"rows\":[\"隐藏数据行\"],");
        var local=ok(actor,post(SUMMARY),Map.of("code","DEMO","plan",plan));
        assertFalse(local.path("aiUsed").asBoolean());
        assertTrue(local.path("summary").asText().contains("私密订单"));
        assertTrue(local.path("summary").asText().contains("结果"));
        ok(actor,put("/api/me/masking"),Map.of("terms",List.of("私密订单")));
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var request=new AtomicReference<JsonNode>();
        var response=new AtomicReference<>("{\"summary\":\" **导入订单，生成结果表。** \"}");
        server.createContext("/v1/chat/completions",exchange->{
            request.set(json.readTree(exchange.getRequestBody()));
            byte[] bytes=json.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",response.get())))));
            exchange.sendResponseHeaders(200,bytes.length);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });
        server.start();
        try{
            long id=ok(actor,post("/api/models"),Map.of("provider","OPENAI_COMPAT","modelName","简介模型","name","简介",
                    "baseUrl","http://127.0.0.1:"+server.getAddress().getPort()+"/v1")).path("id").asLong();
            var body=Map.of("code","DEMO","modelId",id,"plan",plan,"layoutSheets",List.of("封面"));
            var result=ok(actor,post(SUMMARY),body);
            assertTrue(result.path("aiUsed").asBoolean());
            assertEquals("简介模型",result.path("modelName").asText());
            assertEquals("导入订单，生成结果表。",result.path("summary").asText());
            var payload=request.get().at("/messages/1/content").asText();
            assertFalse(payload.contains("私密订单")||payload.contains("隐藏数据行"));
            assertTrue(payload.contains("封面")&&payload.contains("结果"));
            response.set("bad");
            assertFalse(ok(actor,post(SUMMARY),body).path("aiUsed").asBoolean());
        }finally{server.stop(0);}
    }
}
