package com.sheetflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

@org.springframework.test.context.TestPropertySource(properties="sheetflow.model.allow-private-network=true")
class ModelConfigTest extends PlatformTest {
    @org.springframework.beans.factory.annotation.Autowired ModelClient client;
    @Test void sampleRowsRequireExplicitOptIn()throws Exception{
        var actor=admin();
        var data=new HashMap<String,Object>(Map.of("provider","OLLAMA","baseUrl","http://127.0.0.1:11434",
                "name","样本权限","modelName","test","isDefault",true));
        long id=ok(actor,post("/api/models"),data).get("id").asLong();
        try{
            assertFalse(client.byId(id).allowSampleRows());
            assertEquals(16384,client.byId(id).budget().limits.contextTokens());
            var limits=new ModelLimits(1000000,65536,900000,600,22,true,false,true);
            data.put("limits",limits);
            ok(actor,put("/api/models/"+id),data);
            data.remove("limits");
            for(boolean allowed:List.of(true,false)){
                data.put("allowSampleRows",allowed);
                ok(actor,put("/api/models/"+id),data);
                var listed=ok(actor,get("/api/models"),null).get(0);
                assertEquals(id,listed.get("id").asLong());
                assertEquals(limits,client.byId(id).budget().limits);
                assertEquals(1000000,listed.at("/limits/contextTokens").asInt());
                assertEquals(allowed,listed.get("allowSampleRows").asBoolean());
                assertEquals(allowed,client.active(id,"").masked(List.of("隐私")).thinking(ModelClient.ThinkingMode.DEEP).allowSampleRows());
            }
        }finally{ok(actor,delete("/api/models/"+id),null);}
    }
    @Test void maskedCrudAndBothProviders()throws Exception{
        var a=admin();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var requests=new CopyOnWriteArrayList<com.fasterxml.jackson.databind.JsonNode>();
        var auth=new CopyOnWriteArrayList<String>();
        server.createContext("/",exchange->{
            String path=exchange.getRequestURI().getPath();
            var payload=json.readTree(exchange.getRequestBody());
            String content=String.valueOf((char)96).repeat(3)+"json\n{\"message\":\"mock-ok\"}\n"+String.valueOf((char)96).repeat(3);
            var message=Map.of("message",Map.of("content",content));
            auth.add(exchange.getRequestHeaders().getFirst("Authorization"));
            requests.add(payload);
            boolean retry=payload.has("response_format");
            byte[] data=json.writeValueAsBytes(retry?Map.of("error","unsupported response_format"):switch(path){
                case "/api/chat" -> message;
                case "/v1/chat/completions" -> Map.of("choices",List.of(message));
                case "/api/tags" -> Map.of("models",List.of(Map.of("name","qwen")));
                default -> Map.of();
            });
            exchange.sendResponseHeaders(retry?400:200,data.length);
            try(var response=exchange.getResponseBody()){response.write(data);}
        });
        server.start();
        try{
            String base="http://127.0.0.1:"+server.getAddress().getPort();
            for(String provider:List.of("OLLAMA","OPENAI_COMPAT")){
                String url=base+(provider.equals("OLLAMA")?"":"/v1")+"/";
                var data=new HashMap<String,Object>(Map.of("provider",provider,"baseUrl",url,"name","test","modelName","mock",
                        "apiKey","secret-value","isDefault",true));
                long id=ok(a,post("/api/models"),data).get("id").asLong();
                data.put("apiKey","");data.put("name","edited");
                ok(a,put("/api/models/"+id),data);
                var list=ok(a,get("/api/models?all=true"),null);
                assertFalse(list.toString().contains("secret-value"));
                assertTrue(list.at("/0/hasApiKey").asBoolean());
                assertEquals("edited",list.at("/0/name").asText());
                assertTrue(ok(a,post("/api/models/"+id+"/test"),null).get("ok").asBoolean());
                requests.clear();
                var response=send(a,post("/api/flows/agent?code=DEMO"),Map.of("state",Map.of("modelId",id),
                        "messages",List.of(Map.of("content","test")))).andReturn().getResponse().getContentAsString();
                assertTrue(response.contains("mock-ok"));
                assertTrue(response.contains("\"budget\":1000000"));
                assertTrue(response.contains("\"estimated\":true"));
                assertTrue(response.contains("\"generatedBy\":\"mock\""));
                var body=requests.get(0);
                assertEquals("mock",body.path("model").asText());
                if(provider.equals("OLLAMA")){
                    assertEquals("json",body.path("format").asText());
                    assertEquals(4000,body.at("/options/num_predict").asInt());
                    assertEquals("qwen",ok(a,get("/api/models/ollama/tags").param("baseUrl",base),null).get(0).asText());
                }else{
                    assertEquals("json_object",body.at("/response_format/type").asText());
                    assertEquals(32768,body.path("max_tokens").asInt());
                    assertEquals(2,requests.size());
                    assertFalse(requests.get(1).has("response_format"));
                }
                assertTrue(auth.stream().allMatch("Bearer secret-value"::equals));
                ok(a,delete("/api/models/"+id),null);
                int before=requests.size();
                var stale=send(a,post("/api/flows/agent?code=DEMO"),Map.of("state",Map.of("modelId",id),
                        "messages",List.of(Map.of("content","test")))).andReturn().getResponse()
                        .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
                assertTrue(stale.contains("所选模型已停用或不存在"),stale);
                assertFalse(stale.contains("generatedBy"));
                assertEquals(before,requests.size());
                for(String action:List.of("MODEL_CREATE","MODEL_UPDATE","MODEL_DELETE")){
                    var events=ok(a,get("/api/audit?action="+action),null);
                    assertTrue(events.get("total").asInt()>0);
                    assertFalse(events.toString().contains("secret-value"));
                }
                assertTrue(ok(a,get("/api/models"),null).at("/0/isDefault").asBoolean());
            }
        }finally{server.stop(0);}
    }
}
