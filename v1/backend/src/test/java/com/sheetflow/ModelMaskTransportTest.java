package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class ModelMaskTransportTest {
    private static final String FIELD="测试列甲",VALUE="测试\"值$1\\乙",UNUSED="未使用的测试词";
    private final ObjectMapper json=new ObjectMapper();
    private final ModelClient client=new ModelClient(json,null,null,new UrlSafety(true));
    private final List<JsonNode> sent=new CopyOnWriteArrayList<>();
    private final JsonNode data=json.valueToTree(Map.of(FIELD,List.of(VALUE)));
    private final JsonNode schema=json.valueToTree(Map.of("type","object","required",List.of(FIELD),
            "properties",Map.of(FIELD,Map.of("type","array","items",Map.of("type","string","enum",List.of(VALUE))))));
    private HttpServer server;

    @BeforeEach void start()throws IOException{
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            var body=json.readTree(exchange.getRequestBody());
            sent.add(body);
            boolean nativeApi=exchange.getRequestURI().getPath().equals("/api/chat");
            boolean reject=body.path("format").isObject()||body.has("response_format");
            Object reply;
            if(reject)reply=Map.of("error",nativeApi?"unsupported schema":"unsupported response_format");
            else{
                // Echo only what arrived over HTTP, including the provider-specific argument encoding.
                var messages=body.path("messages");
                var message=json.createObjectNode().put("content",messages.get(messages.size()-1).path("content").asText());
                if(body.has("tools"))message.set("tool_calls",messages.get(2).path("tool_calls"));
                var choice=Map.of("message",message);
                reply=nativeApi?choice:Map.of("choices",List.of(choice));
            }
            byte[] bytes=json.writeValueAsBytes(reply);
            exchange.sendResponseHeaders(reject?400:200,bytes.length);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });
        server.start();
    }
    @AfterEach void stop(){server.stop(0);}
    private ModelClient.Model model(String provider){
        String base="http://127.0.0.1:"+server.getAddress().getPort();
        return new ModelClient.Model(provider,base,"transport-test",null).masked(List.of(FIELD,VALUE,UNUSED));
    }
    private void checkWire()throws IOException{
        for(var body:sent){
            assertFalse(body.toString().contains("测试"),"Unmasked text or rule list in request");
            assertTrue(body.path("model").asText().equals("transport-test"));
            assertTrue(body.at("/messages/0/role").asText().equals("system"));
            var masked=json.readTree(body.at("/messages/1/content").asText());
            assertTrue(masked.isObject()&&masked.size()==1);
            String field=masked.fieldNames().next(),value=masked.path(field).path(0).asText();
            assertFalse(field.isBlank()||value.isBlank()||field.equals(value));
            String prompt=body.at("/messages/0/content").asText();
            assertTrue(prompt.contains(field)&&prompt.contains(value));
            var contract=body.has("tools")?body.at("/tools/0/function/parameters"):body.path("format");
            if(contract.isObject()){
                assertTrue(contract.at("/required/0").asText().equals(field));
                assertTrue(contract.path("properties").path(field).at("/items/enum/0").asText().equals(value));
            }
        }
    }

    @ParameterizedTest @ValueSource(strings={"OLLAMA","OPENAI_COMPAT"})
    void schemaFallbackReusesProtectedMessagesAndRestoresJsonOnce(String provider)throws Exception{
        var messages=List.of(Map.of("role","system","content","返回格式\n"+schema),
                Map.of("role","user","content",data.toString()));
        JsonNode before=json.valueToTree(List.of(messages,schema));
        String content=client.structured(model(provider),messages,schema);
        assertEquals(2,sent.size());
        checkWire();
        assertTrue(sent.get(0).path("messages").equals(sent.get(1).path("messages")));
        if(provider.equals("OLLAMA")){
            assertTrue(sent.get(0).path("format").isObject());
            assertTrue(sent.get(1).path("format").asText().equals("json"));
        }else{
            assertTrue(sent.get(0).at("/response_format/type").asText().equals("json_object"));
            assertFalse(sent.get(1).has("response_format"));
        }
        assertTrue(before.equals(json.valueToTree(List.of(messages,schema))),"Caller input mutated");
        assertTrue(data.equals(json.readTree(content)),"Wrong JSON key or escaped value after restoration");
    }

    @ParameterizedTest @ValueSource(strings={"OLLAMA","OPENAI_COMPAT"})
    void toolHistoryAndParametersUseTheSameAliasesAsContent(String provider)throws Exception{
        var args=json.createObjectNode();
        args.putArray("conditions").add(data);
        var function=Map.of("name","inspect","arguments",args.toString());
        var call=Map.of("id","call-1","type","function","function",function);
        List<Map<String,Object>> messages=List.of(
                Map.of("role","system","content",FIELD+" "+VALUE),
                Map.of("role","user","content",data.toString()),
                Map.of("role","assistant","content",FIELD,"tool_calls",List.of(call)),
                Map.of("role","tool","tool_call_id","call-1","content",data.toString()));
        List<Map<String,Object>> tools=List.of(Map.of("type","function","function",
                Map.of("name","inspect","description",FIELD,"parameters",schema)));
        JsonNode before=json.valueToTree(List.of(messages,tools));
        var turn=client.chatWithTools(model(provider),messages,tools);
        assertEquals(1,sent.size());
        checkWire();
        var body=sent.get(0);
        assertTrue(body.at("/tools/0/function/parameters").isObject());
        var sentArgs=body.at("/messages/2/tool_calls/0/function/arguments");
        assertTrue(provider.equals("OLLAMA")?sentArgs.isObject():sentArgs.isTextual());
        var masked=json.readTree(body.at("/messages/1/content").asText());
        assertTrue(ModelClient.arguments(json,sentArgs).at("/conditions/0").equals(masked));
        assertTrue(body.at("/tools/0/function/description").asText().equals(masked.fieldNames().next()));
        assertTrue(before.equals(json.valueToTree(List.of(messages,tools))),"Caller history or tools mutated");
        assertFalse(turn.toolsUnsupported());
        assertEquals(1,turn.toolCalls().size());
        var result=turn.toolCalls().get(0);
        assertTrue(result.id().equals("call-1")&&result.name().equals("inspect"));
        assertTrue(data.equals(json.readTree(turn.content())));
        assertTrue(args.equals(json.readTree(result.arguments())));
    }
}
