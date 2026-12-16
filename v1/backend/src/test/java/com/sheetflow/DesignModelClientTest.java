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
