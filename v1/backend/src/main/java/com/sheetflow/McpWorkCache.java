package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.FlowEngine;
import com.sheetflow.excel.FlowEngine.*;
import java.io.IOException;
import java.lang.ref.SoftReference;
import java.time.*;
import java.util.*;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import static com.sheetflow.McpProtocol.check;

@Component
final class McpWorkCache {
    record Owner(String actor,String code){}
    private record FileKey(String name,String digest){}
    private record Key(Owner owner,LocalDate day,List<Source> sources,List<List<FileKey>> files){}
    private record Entry(Instant expires,SoftReference<Prefix> prefix){}
    private record Saved(Owner owner,Instant expires,String plan){}
    private final Map<Key,Entry> stages=new LinkedHashMap<>();
    private final Map<String,Saved> plans=new LinkedHashMap<>();
    private static final Duration TTL=Duration.ofMinutes(10);
    @Scheduled(fixedDelay=60000)
    synchronized void expire(){
        var now=Instant.now();
        stages.values().removeIf(v->v.expires.isBefore(now)||v.prefix.get()==null);
        plans.values().removeIf(v->v.expires.isBefore(now));
    }
    private static <K,V> void store(Map<K,V> map,K key,V value,int limit){
        map.remove(key);
        map.put(key,value);
        if(map.size()>limit)map.remove(map.keySet().iterator().next());
    }
    Preview run(Owner owner,FlowEngine engine,Plan plan,List<List<Upload>> uploads){
        var files=uploads.stream().map(group->group.stream().map(f->
                new FileKey(f.name(),DigestUtils.sha256Hex(f.bytes()))).toList()).toList();
        var key=new Key(owner,LocalDate.now(),plan.sources(),files);
        Entry entry;
        synchronized(this){expire();entry=stages.get(key);}
        var result=engine.resume(plan,uploads,entry==null?null:entry.prefix.get());
        var prefix=engine.snapshot(plan);
        if(prefix!=null)synchronized(this){
            store(stages,key,new Entry(Instant.now().plus(TTL),new SoftReference<>(prefix)),2);
        }
        return result;
    }
    synchronized String remember(Owner owner,String text){
        expire();
        var ref=UUID.randomUUID().toString();
        store(plans,ref,new Saved(owner,Instant.now().plus(TTL),text),128);
        return ref;
    }
    // A reference identifies an immutable plan, never a permission or a file handle.
    String resolve(Owner owner,String raw,ObjectMapper json)throws IOException{
        if(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>McpProtocol.MAX_PLAN)throw new IllegalArgumentException("方案不能超过 32000 字节");
        JsonNode request;
        try{request=json.readTree(raw);}catch(IOException e){throw new IllegalArgumentException("方案 JSON 格式无效");}
        if(!request.has("baseRef"))return raw;
        check(request.size()==(request.has("patch")?2:1),"baseRef 只能与 patch 一起使用");
        Saved saved;
        synchronized(this){expire();saved=plans.get(request.path("baseRef").asText());}
        check(saved!=null&&saved.owner.equals(owner),"方案引用无效或已过期，请重传完整 plan");
        if(!request.has("patch"))return saved.plan;
        var ops=request.get("patch");
        check(ops.isArray()&&ops.size()<=64,"patch 最多 64 项");
        var root=json.readTree(saved.plan);
        for(var op:ops){
            String path=op.path("path").asText(),action=op.path("op").asText();
            check(path.matches("/(steps|bindings|outputs)(/[0-9]{1,3}|/-)?(/[A-Za-z]+)?")&&
                    Set.of("add","remove","replace").contains(action),"仅支持 steps、bindings、outputs 的 add/remove/replace");
            int split=path.lastIndexOf('/');
            var parent=root.at(path.substring(0,split));
            String key=path.substring(split+1);
            boolean remove=action.equals("remove"),add=action.equals("add");
            check(remove||op.hasNonNull("value"),"修改缺少 value");
            check(op.size()==(remove?2:3),"请检查修改字段");
            if(parent instanceof ArrayNode array){
                check(key.matches("[0-9]{1,3}")||add&&key.equals("-"),"数组位置无效");
                int index=key.equals("-")?array.size():Integer.parseInt(key);
                check(index<array.size()||add&&index==array.size(),"数组位置越界");
                if(remove)array.remove(index);
                else if(add)array.insert(index,op.get("value"));
                else array.set(index,op.get("value"));
            }else{
                check(parent instanceof ObjectNode&&(add||parent.has(key)),"修改路径不存在");
                if(remove)((ObjectNode)parent).remove(key);
                else ((ObjectNode)parent).set(key,op.get("value"));
            }
        }
        return root.toString();
    }
}
