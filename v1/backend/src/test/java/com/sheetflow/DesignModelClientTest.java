package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import static org.junit.jupiter.api.Assertions.*;

class DesignModelClientTest {
    @Test void retryShortensOnlyCurrentTurnAndNeverExecutesPartialTools()throws Exception{
        var json=new ObjectMapper();
        var requests=new CopyOnWriteArrayList<JsonNode>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            var body=json.readTree(exchange.getRequestBody());
            requests.add(body);
            int n=requests.size();
            var choice=json.createObjectNode().put("finish_reason",n==1?"length":"stop");
            var answer=choice.putObject("message").put("content",n==1?"discard-this":"{\"ok\":true}");
            if(n==1)answer.putArray("tool_calls").addObject().putObject("function").put("name","test_plan").put("arguments","{}");
            byte[] bytes=json.writeValueAsBytes(n==2?Map.of("error","unsupported max_tokens"):Map.of("choices",List.of(choice)));
            exchange.sendResponseHeaders(n==2?400:200,bytes.length);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });
        server.start();
        try{
            var client=new ModelClient(json,null,null,new UrlSafety(true));
            var model=new ModelClient.Model("OPENAI_COMPAT","http://127.0.0.1:"+server.getAddress().getPort(),"test",null)
                    .thinking(ModelClient.ThinkingMode.DEEP).masked(List.of("私有客户"));
            List<Map<String,Object>> input=List.of(Map.of("role","system","content","format"),
                    Map.of("role","user","content","私有客户"));
            var result=client.chatWithTools(model,input,new AgentTools(json,null).toolDefinitions());
            assertTrue(result.toolCalls().isEmpty());
            assertTrue(json.readTree(result.content()).path("ok").asBoolean());
            assertEquals(3,requests.size());
            assertEquals(2,model.budget().snapshot().get("calls"));
            assertEquals(16384,model.budget().snapshot().get("outputCap"));
            assertEquals(32768,requests.get(1).path("max_tokens").asInt());
            assertEquals(16384,requests.get(2).path("max_tokens").asInt());
            assertFalse(requests.get(1).path("enable_thinking").asBoolean(true));
            assertEquals(requests.get(0).at("/messages/1"),requests.get(2).at("/messages/1"));
            assertFalse(requests.toString().contains("私有客户"));
            assertFalse(requests.toString().contains("discard-this"));
            assertEquals("format",input.get(0).get("content"));
        }finally{server.stop(0);}
    }


    @Test void structuredRepliesRespectTokenLimitsEvenAfterAClosingBrace()throws Exception{
        var json=new ObjectMapper();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            var request=json.readTree(exchange.getRequestBody());
            boolean ollama=exchange.getRequestURI().getPath().endsWith("/api/chat");
            var choice=json.createObjectNode().put(ollama?"done_reason":"finish_reason","length");
            if(request.path("model").asText().equals("nested"))
                choice.putObject("message").put("content","{\"version\":1,\"steps\":[{\"op\":\"filter\"}");
            byte[] bytes=json.writeValueAsBytes(ollama?choice:Map.of("choices",List.of(choice)));
            exchange.sendResponseHeaders(200,bytes.length);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });
        server.start();
        try{
            var client=new ModelClient(json,null,null,new UrlSafety(true));
            String base="http://127.0.0.1:"+server.getAddress().getPort();
            var schema=DesignProtocol.work(DesignProtocol.operations("subset"));
            for(String provider:List.of("OLLAMA","OPENAI_COMPAT"))for(String name:List.of("nested","absent")){
                var model=new ModelClient.Model(provider,base,name,null);
                var error=assertThrows(IOException.class,()->client.structured(model,List.of(),schema));
                assertEquals("truncated",error.getMessage(),provider+" "+name);
            }
        }finally{server.stop(0);}
    }

    @Test void schemaNegotiationKeepsTheConfiguredModelAndAlwaysChecksTheResult()throws Exception{
        var json=new ObjectMapper();
        var requests=new CopyOnWriteArrayList<JsonNode>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            var payload=json.readTree(exchange.getRequestBody());
            requests.add(payload);
            String model=payload.path("model").asText();
            boolean ollama=exchange.getRequestURI().getPath().endsWith("/api/chat");
            int status=200;
            Object data;
            if(model.equals("unavailable")){
                status=503;data=Map.of("error","unavailable");
            }else if(model.equals("old")&&payload.path("format").isObject()){
                status=422;data=Map.of("error","Schema format is not supported");
            }else{
                String content=model.equals("compatible")?"[{\"version\":1}]":"{\"version\":1,\"from\":\"结果\"}";
                var answer=Map.of("message",Map.of("content",content));
                data=ollama?answer:Map.of("choices",List.of(answer));
            }
            byte[] bytes=json.writeValueAsBytes(data);
            exchange.sendResponseHeaders(status,bytes.length);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });
        server.start();
        try{
            var client=new ModelClient(json,null,null,new UrlSafety(true));
            String base="http://127.0.0.1:"+server.getAddress().getPort();
            var schema=DesignProtocol.repairOutputSource(Set.of("结果"));
            var messages=List.of(Map.of("role","system","content",DesignProtocol.signature(schema)));
            for(String name:List.of("native","old","compatible","unavailable")){
                requests.clear();
                var model=new ModelClient.Model(name.equals("compatible")?"OPENAI_COMPAT":"OLLAMA",base,name,null);
                if(name.equals("unavailable")){
                    assertThrows(IOException.class,()->client.structured(model,messages,schema));
                    assertEquals(1,requests.size());
                }else{
                    var reply=client.structured(model,messages,schema);
                    assertEquals(name.equals("old")?2:1,requests.size());
                    if(name.equals("compatible")){
                        assertEquals("json_object",requests.get(0).at("/response_format/type").asText());
                        assertThrows(DesignProtocol.Invalid.class,()->DesignProtocol.parse(json,reply));
                    }else{
                        assertEquals(schema,requests.get(0).path("format"));
                        if(name.equals("old"))assertEquals("json",requests.get(1).path("format").asText());
                        DesignProtocol.check(DesignProtocol.parse(json,reply),schema,"$");
                    }
                }
                for(var req:requests){
                    assertEquals(name,req.path("model").asText());
                    assertEquals(json.valueToTree(messages),req.path("messages"));
                }
            }
        }finally{server.stop(0);}
    }
}
