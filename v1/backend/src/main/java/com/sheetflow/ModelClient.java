package com.sheetflow;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Component;

@Component
class ModelClient {
    record Model(String provider,String baseUrl,String modelName,@JsonIgnore String key){}
    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final HttpClient http=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
    private final UrlSafety safety;
    private final RowMapper<Model> read;
    ModelClient(ObjectMapper json){this(json,null,null,new UrlSafety(false));}
    @org.springframework.beans.factory.annotation.Autowired
    ModelClient(ObjectMapper json,JdbcTemplate db,SecretBox secrets,UrlSafety safety){
        this.json=json;this.db=db;this.safety=safety;
        read=(r,i)->new Model(r.getString("provider"),r.getString("base_url"),
            r.getString("model_name"),secrets.decrypt(r.getString("api_key")));
    }
    Model active(long id,String fallback){
        if(db==null)return new Model("OLLAMA","http://127.0.0.1:11434",fallback,null);
        return db.query("SELECT * FROM ai_model_config WHERE enabled=TRUE ORDER BY (id=?) DESC,is_default DESC,id LIMIT 1",
                read,id).stream().findFirst().orElse(new Model("OLLAMA","http://127.0.0.1:11434",fallback,null));
    }
    Optional<Model> enabled(Long id){
        if(id==null)return db.query("SELECT * FROM ai_model_config WHERE enabled=TRUE ORDER BY is_default DESC,id LIMIT 1",read)
                .stream().findFirst();
        return db.query("SELECT * FROM ai_model_config WHERE enabled=TRUE AND id=?",read,id).stream().findFirst();
    }
    Model byId(long id){
        return db.query("SELECT * FROM ai_model_config WHERE id=?",read,id).stream().findFirst()
                .orElseThrow(()->new IllegalArgumentException("模型不存在"));
    }
    private HttpRequest.Builder request(String provider,String url,String key,Duration timeout){
        var req=HttpRequest.newBuilder(safety.check(provider,url)).timeout(timeout);
        if(key!=null&&!key.isBlank())req.header("Authorization","Bearer "+key);
        return req;
    }
    List<String> tags(String base) throws IOException,InterruptedException {
        var models=db.query("SELECT * FROM ai_model_config WHERE provider='OLLAMA' AND base_url=? ORDER BY id",read,base)
                .stream().filter(m->m.baseUrl.equals(base)).toList();
        if(models.isEmpty()&&!Set.of("localhost","127.0.0.1","[::1]").contains(URI.create(base).getHost()))
            throw new IllegalArgumentException("只支持读取本机或已配置的 Ollama 地址");
        var req=request("OLLAMA",base+"/api/tags",models.isEmpty()?null:models.get(0).key,Duration.ofSeconds(5)).GET().build();
        var response=http.send(req,HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()!=200)throw new IOException();
        var names=new ArrayList<String>();
        for(var model:json.readTree(response.body()).path("models"))if(model.path("name").isTextual())names.add(model.get("name").asText());
        return names;
    }
    String chat(Model m,List<Map<String,String>> messages,boolean test)throws IOException,InterruptedException{
        boolean ollama=m.provider.equals("OLLAMA");
        String path=ollama?"/api/chat":m.baseUrl.endsWith("/chat/completions")?"":"/chat/completions";
        var payload=new LinkedHashMap<String,Object>();
        payload.put("model",m.modelName);
        payload.put("messages",messages);
        payload.put("stream",false);
        int limit=test?8:(ollama?4000:8192);
        if(ollama){
            payload.put("think",false);
            payload.put("format","json");
            payload.put("keep_alive","3m");
            payload.put("options",Map.of("num_ctx",16384,"num_predict",limit,"temperature",0));
        }else{
            payload.put("temperature",0);
            payload.put("max_tokens",limit);
            payload.put("response_format",Map.of("type","json_object"));
            if(m.baseUrl.toLowerCase(Locale.ROOT).contains("aliyuncs.com")||m.modelName.toLowerCase(Locale.ROOT).startsWith("qwen3"))
                payload.put("enable_thinking",false);
        }
        boolean triedThinkingToggle=false;
        long deadline=System.nanoTime()+Duration.ofSeconds(test?15:120).toNanos();
        while(true){
            var timeout=Duration.ofNanos(deadline-System.nanoTime());
            if(timeout.isNegative()||timeout.isZero())throw new HttpTimeoutException("timeout");
            var post=request(m.provider,m.baseUrl+path,m.key,timeout).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
            var res=http.send(post,HttpResponse.BodyHandlers.ofString());
            if(res.statusCode()==400&&res.body().contains("response_format")&&payload.remove("response_format")!=null)continue;
            if(res.statusCode()==400&&res.body().contains("enable_thinking")&&!triedThinkingToggle){
                triedThinkingToggle=true;
                if(payload.containsKey("enable_thinking"))payload.remove("enable_thinking");
                else payload.put("enable_thinking",false);
                continue;
            }
            if(res.statusCode()!=200)throw new IOException("HTTP "+res.statusCode());
            var data=json.readTree(res.body());
            var choice=ollama?data:data.path("choices").path(0);
            var content=choice.path("message").path("content");
            if(!content.isTextual())throw new IOException("empty_content");
            String cleaned=stripJson(content.asText());
            if("length".equals(choice.path("finish_reason").asText())&&!cleaned.endsWith("}"))
                throw new IOException("truncated");
            return cleaned;
        }
    }
    static String stripJson(String raw){
        String s=raw.strip()
                .replaceFirst("(?is)^<think>.*?</think>\\s*","")
                .replaceFirst("(?i)^```(?:json)?\\s*","")
                .replaceFirst("\\s*```$","")
                .strip();
        if(!s.startsWith("{")){
            int start=s.indexOf('{'),end=s.lastIndexOf('}');
            if(start>=0&&end>start)s=s.substring(start,end+1);
        }
        return s;
    }
}
