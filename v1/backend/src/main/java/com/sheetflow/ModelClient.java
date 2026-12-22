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
    enum ThinkingMode { DEFAULT, DEEP }
    record Model(String provider,String baseUrl,String modelName,@JsonIgnore String key,@JsonIgnore ModelMask mask,
                 @JsonIgnore ThinkingMode thinking,boolean allowSampleRows){
        Model(String provider,String baseUrl,String modelName,String key,ModelMask mask){
            this(provider,baseUrl,modelName,key,mask,ThinkingMode.DEFAULT,false);
        }
        Model thinking(ThinkingMode mode){return new Model(provider,baseUrl,modelName,key,mask,mode,allowSampleRows);}
        Model(String provider,String baseUrl,String modelName,String key){this(provider,baseUrl,modelName,key,null);}
        Model masked(List<String> terms){
            return terms.isEmpty()?this:new Model(provider,baseUrl,modelName,key,new ModelMask(terms),thinking,allowSampleRows);
        }
        String restore(String reply){return mask==null?reply:mask.restore(reply);}
    }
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
            r.getString("model_name"),secrets.decrypt(r.getString("api_key")),null,ThinkingMode.DEFAULT,r.getBoolean("allow_sample_rows"));
    }
    Model active(long id,String fallback){
        if(db==null)return new Model("OLLAMA","http://127.0.0.1:11434",fallback,null);
        if(id>0)return enabled(id).orElseThrow(()->new IllegalArgumentException("model_unavailable"));
        return enabled(null).orElse(new Model("OLLAMA","http://127.0.0.1:11434",fallback,null));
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
        return send(m,messages,test,List.of()).content();
    }
    // The same contract is checked locally, including when a provider only
    // supports JSON mode. A format downgrade must never change the model.
    String structured(Model m,List<Map<String,String>> messages,JsonNode schema)throws IOException,InterruptedException{
        return send(m,messages,false,List.of(),schema).content();
    }
    static JsonNode arguments(ObjectMapper json,JsonNode value)throws IOException{
        for(int depth=0;depth<4&&value.isTextual();depth++){
            String raw=value.asText().strip();
            if(raw.isEmpty())return json.createObjectNode();
            value=json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(raw);
        }
        if(value.isNull()||value.isMissingNode())return json.createObjectNode();
        if(!value.isObject())throw new IOException("invalid_arguments");
        return value;
    }
    record ToolCall(String id,String name,String arguments){}
    record ChatTurn(String content,List<ToolCall> toolCalls,boolean toolsUnsupported){}
    ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> tools)throws IOException,InterruptedException{
        if(!m.provider.equals("OLLAMA"))return send(m,messages,false,tools);
        var nativeMessages=json.valueToTree(messages);
        for(var msg:nativeMessages)for(var call:msg.path("tool_calls")){
            var fn=(com.fasterxml.jackson.databind.node.ObjectNode)call.get("function");
            try{fn.set("arguments",arguments(json,fn.path("arguments")));}
            catch(IOException malformed){fn.putObject("arguments");}
        }
        return send(m,nativeMessages,false,tools);
    }
    private ChatTurn send(Model m,Object messages,boolean test,List<Map<String,Object>> tools)throws IOException,InterruptedException{
        return send(m,messages,test,tools,null);
    }
    private ChatTurn send(Model m,Object messages,boolean test,List<Map<String,Object>> tools,JsonNode schema)throws IOException,InterruptedException{
        boolean ollama=m.provider.equals("OLLAMA");
        String path=ollama?"/api/chat":m.baseUrl.endsWith("/chat/completions")?"":"/chat/completions";
        var payload=new LinkedHashMap<String,Object>();
        payload.put("model",m.modelName);
        payload.put("messages",messages);
        payload.put("stream",false);
        int limit=test?8:(ollama?4000:8192);
        if(ollama){
            payload.put("think",false);
            payload.put("format",schema==null?"json":schema);
            payload.put("keep_alive","3m");
            payload.put("options",Map.of("num_ctx",16384,"num_predict",limit,"temperature",0));
        }else{
            payload.put("temperature",0);
            payload.put("max_tokens",limit);
            payload.put("response_format",Map.of("type","json_object"));
            if(m.thinking==ThinkingMode.DEEP||m.baseUrl.toLowerCase(Locale.ROOT).contains("aliyuncs.com")||m.modelName.toLowerCase(Locale.ROOT).startsWith("qwen3"))
                payload.put("enable_thinking",m.thinking==ThinkingMode.DEEP);
        }
        if(!tools.isEmpty()){
            payload.remove("format");
            payload.remove("response_format");
            payload.put("tools",tools);
            if(!ollama)payload.put("tool_choice","auto");
        }
        if(m.mask()!=null)m.mask().protect(json,payload);
        boolean triedThinkingToggle=false;
        long deadline=System.nanoTime()+Duration.ofSeconds(test?15:120).toNanos();
        while(true){
            var timeout=Duration.ofNanos(deadline-System.nanoTime());
            if(timeout.isNegative()||timeout.isZero())throw new HttpTimeoutException("timeout");
            var post=request(m.provider,m.baseUrl+path,m.key,timeout).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
            var res=http.send(post,HttpResponse.BodyHandlers.ofString());
            if(ollama&&payload.get("format") instanceof JsonNode&&Set.of(400,422).contains(res.statusCode())
                    &&res.body().matches("(?is).*(format|schema|grammar).*")){
                payload.put("format","json");
                continue;
            }
            if(Set.of(400,422).contains(res.statusCode())&&res.body().toLowerCase(Locale.ROOT).contains("tool_choice")&&payload.remove("tool_choice")!=null)continue;
            if(res.statusCode()==400&&res.body().contains("response_format")&&payload.remove("response_format")!=null)continue;
            if(Set.of(400,422).contains(res.statusCode())&&res.body().contains("enable_thinking")&&!triedThinkingToggle){
                triedThinkingToggle=true;
                if(payload.containsKey("enable_thinking"))payload.remove("enable_thinking");
                else payload.put("enable_thinking",false);
                continue;
            }
            if(ollama&&res.statusCode()==400&&res.body().contains("think")&&payload.remove("think")!=null)continue;
            if(!tools.isEmpty()&&Set.of(400,404,422).contains(res.statusCode()))return new ChatTurn("",List.of(),true);
            if(res.statusCode()!=200)throw new IOException("HTTP "+res.statusCode());
            var data=json.readTree(res.body());
            var choice=ollama?data:data.path("choices").path(0);
            // The last brace can belong to a nested object. Honor explicit token
            // limits before parsing structured output, even when content is absent.
            boolean lengthLimit="length".equals(choice.path("finish_reason").asText());
            if(schema!=null&&(lengthLimit||ollama&&"length".equals(choice.path("done_reason").asText())))
                throw new IOException("truncated");
            var content=choice.path("message").path("content");
            var calls=new ArrayList<ToolCall>();
            var ids=new HashSet<String>();
            if(!tools.isEmpty())for(var call:choice.path("message").path("tool_calls")){
                var fn=call.path("function");
                var args=fn.path("arguments");
                String normalized;
                try{normalized=arguments(json,args).toString();}
                catch(IOException malformed){normalized=args.asText(args.toString());}
                String id=call.path("id").asText("");
                if(id.isBlank()||!ids.add(id))id=UUID.randomUUID().toString();
                calls.add(new ToolCall(id,fn.path("name").asText(),m.restore(normalized)));
            }
            if(!calls.isEmpty())return new ChatTurn(m.restore(stripJson(content.asText(""))),calls,false);
            if(lengthLimit&&(!content.isTextual()||content.asText().isBlank()))throw new IOException("truncated");
            if(!content.isTextual())throw new IOException("empty_content");
            String cleaned=schema==null?stripJson(content.asText()):content.asText().strip();
            if(lengthLimit&&!cleaned.endsWith("}"))
                throw new IOException("truncated");
            return new ChatTurn(m.restore(cleaned),List.of(),false);
        }
    }
    static String unfence(String raw){
        return raw.strip()
                .replaceFirst("(?is)^<think>.*?</think>\\s*","")
                .replaceFirst("(?i)^```(?:json)?\\s*","")
                .replaceFirst("\\s*```$","")
                .strip();
    }
    static String stripJson(String raw){
        String s=unfence(raw);
        if(!s.startsWith("{")){
            int start=s.indexOf('{'),end=s.lastIndexOf('}');
            if(start>=0&&end>start)s=s.substring(start,end+1);
        }
        return s;
    }
}
