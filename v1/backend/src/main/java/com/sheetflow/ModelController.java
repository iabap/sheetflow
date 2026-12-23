package com.sheetflow;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/models")
class ModelController {
    private final AuditService audit;
    private final JdbcTemplate db;
    private final ModelClient client;
    private final SecurityConfig.SubjectAccess access;
    private final SecretBox secrets;
    private final UrlSafety safety;
    ModelController(JdbcTemplate db,ModelClient client,SecurityConfig.SubjectAccess access,SecretBox secrets,UrlSafety safety,AuditService audit){
        this.audit=audit;

        this.secrets=secrets;this.safety=safety;
        this.db=db;this.client=client;this.access=access;
    }
    record View(long id,String name,String provider,String baseUrl,String modelName,boolean hasApiKey,String apiKeyMask,
                boolean isDefault,boolean enabled,String createdBy,Instant createdAt,boolean allowSampleRows,boolean pythonAnalysis,ModelLimits limits){}
    record Edit(String name,String provider,String baseUrl,String modelName,String apiKey,boolean clearApiKey,
                boolean isDefault,Boolean enabled,boolean allowSampleRows,ModelLimits limits){}
    @GetMapping Object list(Authentication actor,@RequestParam(defaultValue="false") boolean all){
        boolean admin=access.isAdmin(actor);
        String filter=all&&admin?"":" WHERE enabled=TRUE";
        return db.query("SELECT id,name,provider,base_url,model_name,api_key IS NOT NULL,is_default,enabled,created_by,created_at,allow_sample_rows,model_limits FROM ai_model_config"
                +filter+" ORDER BY is_default DESC,id",(r,i)->new View(r.getLong(1),r.getString(2),r.getString(3),admin?r.getString(4):"",
                r.getString(5),r.getBoolean(6),r.getBoolean(6)?"••••••••":"",r.getBoolean(7),r.getBoolean(8),admin?r.getString(9):"",
                r.getTimestamp(10).toInstant(),r.getBoolean(11),r.getBoolean(11)&&PythonAnalysis.enabled(),ModelLimits.decode(r.getString(3),r.getString(12))));
    }
    @Transactional
    @PostMapping public Object create(Authentication actor,@RequestBody Edit e){return save(actor,null,e);}
    @Transactional
    @PutMapping("/{id}") public Object update(Authentication actor,@PathVariable long id,@RequestBody Edit e){return save(actor,id,e);}
    private void lockModels(){db.queryForList("SELECT id FROM ai_model_config ORDER BY id FOR UPDATE",Long.class);}
    private Object save(Authentication actor,Long id,Edit e){
        access.requireAdmin(actor);
        if(e.provider==null||!Set.of("OLLAMA","OPENAI_COMPAT").contains(e.provider)||e.name==null||e.name.isBlank()
                ||e.name.length()>80||e.modelName==null||e.modelName.isBlank()||e.modelName.length()>128)
            throw new IllegalArgumentException("请核对模型类型、显示名称和模型名称");
        String url=safety.base(e.provider,e.baseUrl);
        boolean enabled=!Boolean.FALSE.equals(e.enabled);
        boolean preferred=e.isDefault&&enabled;
        String key=e.clearApiKey||e.apiKey==null||e.apiKey.isBlank()?null:e.apiKey.strip();
        if(key!=null&&!key.matches("[!-~]{1,512}"))throw new IllegalArgumentException("API Key 格式无效");
        lockModels();
        if(preferred)db.update("UPDATE ai_model_config SET is_default=FALSE WHERE is_default=TRUE");
        boolean creating=id==null;
        if(creating){
            var holder=new org.springframework.jdbc.support.GeneratedKeyHolder();
            Object[] args={e.name.strip(),e.provider,url,e.modelName.strip(),secrets.encrypt(key),preferred,enabled,access.username(actor),e.allowSampleRows};
            db.update(c->{
                var st=c.prepareStatement("INSERT INTO ai_model_config(name,provider,base_url,model_name,api_key,is_default,enabled,created_by,allow_sample_rows) VALUES(?,?,?,?,?,?,?,?,?)",new String[]{"id"});
                for(int i=0;i<args.length;i++)st.setObject(i+1,args[i]);
                return st;
            },holder);
            id=holder.getKey().longValue();
        }else{
            var old=client.byId(id);
            if(key==null&&!e.clearApiKey&&old.key()!=null){
                if(!url.equals(old.baseUrl()))throw new IllegalArgumentException("更换接口地址时请重新输入或清除原 API Key");
                key=old.key();
            }
            db.update("UPDATE ai_model_config SET name=?,provider=?,base_url=?,model_name=?,api_key=?,is_default=?,enabled=?,allow_sample_rows=? WHERE id=?",
                    e.name.strip(),e.provider,url,e.modelName.strip(),secrets.encrypt(key),preferred,enabled,e.allowSampleRows,id);
        }
        if(e.limits!=null)db.update("UPDATE ai_model_config SET model_limits=? WHERE id=?",e.limits.encode(),id);
        promote();
        audit.record(actor,null,creating?"MODEL_CREATE":"MODEL_UPDATE",id.toString(),e.provider);
        return Map.of("id",id);
    }
    private void promote(){
        var ids=db.queryForList("SELECT id FROM ai_model_config WHERE enabled=TRUE ORDER BY is_default DESC,id LIMIT 1",Long.class);
        if(!ids.isEmpty())db.update("UPDATE ai_model_config SET is_default=TRUE WHERE id=?",ids.get(0));
    }
    @Transactional
    @DeleteMapping("/{id}") public Object delete(Authentication actor,@PathVariable long id){
        access.requireAdmin(actor);
        lockModels();
        int deleted=db.update("DELETE FROM ai_model_config WHERE id=?",id);
        promote();
        if(deleted>0)audit.record(actor,null,"MODEL_DELETE",Long.toString(id),"");
        return Map.of("deleted",deleted);
    }
    @PostMapping("/{id}/test") Object test(Authentication actor,@PathVariable long id){
        access.requireAdmin(actor);
        long start=System.nanoTime();
        String error=null;
        var model=client.byId(id);
        safety.check(model.provider(),model.baseUrl());
        try{client.chat(model,List.of(Map.of("role","user","content","Reply with JSON {}")),true);}
        catch(InterruptedException ex){Thread.currentThread().interrupt();error="连接已中断";}
        catch(java.net.http.HttpTimeoutException ex){error="连接超时，请检查服务是否就绪";}
        catch(IOException ex){error="连接失败，请检查地址、模型名称和 API Key";
            if(Objects.toString(ex.getMessage(),"").matches("HTTP [0-9]{3}"))error+=" ("+ex.getMessage()+")";}
        return Map.of("ok",error==null,"latencyMs",(System.nanoTime()-start)/1000000,"message",error==null?"连接正常":error);
    }
    @GetMapping("/ollama/tags") Object tags(Authentication actor,@RequestParam(defaultValue="http://127.0.0.1:11434") String baseUrl){
        access.requireAdmin(actor);
        try{return client.tags(safety.base("OLLAMA",baseUrl));}
        catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IllegalArgumentException("连接已中断");}
        catch(IOException ex){throw new IllegalArgumentException("无法读取 Ollama 模型，请核对地址和服务状态");}
    }
}
