package com.company.confirmation;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class SecurityHardeningTest extends PlatformTest {
    @Autowired SecretBox box;
    @Autowired ModelClient client;
    @Test void roundTripAndTamperDetection(@TempDir Path dir)throws Exception{
        var first=new SecretBox("",dir.toString(),db);
        var second=new SecretBox("",dir.toString(),db);
        var encrypted=first.encrypt("示例-token");
        assertTrue(encrypted.startsWith("enc:v1:"));
        assertNotEquals(encrypted,first.encrypt("示例-token"));
        assertEquals("示例-token",second.decrypt(encrypted));
        assertEquals("legacy",box.decrypt("legacy"));
        assertNull(box.encrypt(" "));
        assertNull(box.decrypt(null));
        var data=Base64.getDecoder().decode(encrypted.substring(7));
        data[data.length-1]^=1;
        assertThrows(IllegalStateException.class,()->first.decrypt("enc:v1:"+Base64.getEncoder().encodeToString(data)));
        assertThrows(IllegalStateException.class,()->new SecretBox("AAAA",dir.toString(),db));
        assertThrows(IllegalStateException.class,()->new SecretBox("%%",dir.toString(),db));
        var configured=new SecretBox(Base64.getEncoder().encodeToString(new byte[32]),dir.toString(),db);
        assertThrows(IllegalStateException.class,()->configured.decrypt(encrypted));
    }
    @Test void encryptsWritesAndMigratesOnce()throws Exception{
        var actor=admin();
        var data=new HashMap<String,Object>(Map.of("name","fixture","provider","OLLAMA","baseUrl","http://127.0.0.1:11434",
                "modelName","mock","apiKey","k".repeat(512)));
        long id=ok(actor,post("/api/models"),data).path("id").asLong();
        String sql="SELECT api_key FROM ai_model_config WHERE id=?";
        assertTrue(db.queryForObject(sql,String.class,id).startsWith("enc:v1:"));
        assertEquals(data.get("apiKey"),client.byId(id).key());
        data.put("apiKey","updated");
        ok(actor,put("/api/models/"+id),data);
        assertTrue(db.queryForObject(sql,String.class,id).startsWith("enc:v1:"));
        assertEquals("updated",client.byId(id).key());
        db.update("UPDATE ai_model_config SET api_key='legacy' WHERE id=?",id);
        try(var context=new org.springframework.context.annotation.AnnotationConfigApplicationContext()){
            context.registerBean(SecretBox.class,()->box);
            context.refresh();
        }
        var stored=db.queryForObject(sql,String.class,id);
        assertTrue(stored.startsWith("enc:v1:"));
        assertEquals("legacy",client.byId(id).key());
        box.migrate();
        assertEquals(stored,db.queryForObject(sql,String.class,id));
    }
    @Test void privateAndMetadataRules(){
        var strict=new UrlSafety(false);
        for(String url:List.of("http://10.0.0.1:8080","http://[fc00::1]","http://192.168.1.1","http://172.16.1.1"))
            for(String provider:List.of("OPENAI_COMPAT","OLLAMA"))
                assertThrows(IllegalArgumentException.class,()->strict.base(provider,url));
        assertThrows(IllegalArgumentException.class,()->strict.base("OPENAI_COMPAT","http://127.0.0.1:8080"));
        strict.base("OLLAMA","http://127.0.0.1:11434");
        strict.base("OLLAMA","http://[::1]");
        strict.base("OPENAI_COMPAT","https://8.8.8.8");
        var relaxed=new UrlSafety(true);
        relaxed.base("OPENAI_COMPAT","http://127.0.0.1:8080");
        relaxed.base("OPENAI_COMPAT","http://10.0.0.1:8080");
        for(var policy:List.of(strict,relaxed))for(String provider:List.of("OPENAI_COMPAT","OLLAMA"))
            for(String host:List.of("169.254.169.254/latest/meta-data","100.100.100.200/","0.0.0.0","224.0.0.1","[fe80::1]","[::]","[ff02::1]","[::ffff:169.254.169.254]"))
                assertThrows(IllegalArgumentException.class,()->policy.base(provider,"http://"+host));
    }
    @Test void doesNotFollowModelRedirects()throws Exception{
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var requests=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/",exchange->{
            requests.incrementAndGet();
            exchange.getResponseHeaders().add("Location","/other");
            exchange.sendResponseHeaders(302,-1);
            exchange.close();
        });
        server.start();
        try{
            var model=new ModelClient.Model("OLLAMA","http://127.0.0.1:"+server.getAddress().getPort(),"fixture",null);
            assertThrows(java.io.IOException.class,()->client.chat(model,List.of(),true));
            assertEquals(1,requests.get());
        }finally{server.stop(0);}
    }
    @Test void rejectsStoredDestinationsAndTags()throws Exception{
        var actor=admin();
        String url="http://169.254.169.254";
        send(actor,post("/api/models"),Map.of("name","fixture","provider","OPENAI_COMPAT","baseUrl",url,"modelName","mock"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("禁止访问云元数据或链路本地地址"));
        send(actor,get("/api/models/ollama/tags").param("baseUrl",url),null).andExpect(status().isBadRequest());
        db.update("UPDATE ai_model_config SET base_url=?",url);
        var model=client.active(0,"mock");
        assertThrows(IllegalArgumentException.class,()->client.chat(model,List.of(),true));
        send(actor,post("/api/models/1/test"),null).andExpect(status().isBadRequest());
    }
}
