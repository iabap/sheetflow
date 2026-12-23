package com.sheetflow;

import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import jakarta.annotation.*;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;

@Service
class AgentWorkspaceService {
    record Stored(String name,Path path,ParsedSource parsed){
        Stored(String name,Path path){this(name,path,null);}
    }
    record Workspace(String id,String ownerUsername,String subjectCode,Plan basePlan,List<List<Stored>> sources,
                     Path layout,String referenceFilename,Path reference,int referenceFiles,Instant createdAt,Instant lastAccessAt){
        byte[] layoutBytes()throws IOException{return layout==null?null:Files.readAllBytes(layout);}
        byte[] referenceBytes()throws IOException{return reference==null?null:Files.readAllBytes(reference);}
        List<List<Upload>> inputs()throws IOException{
            var inputs=new ArrayList<List<Upload>>();
            for(var group:sources){
                var files=new ArrayList<Upload>();
                for(var f:group)files.add(new Upload(f.name,Files.readAllBytes(f.path),f.parsed));
                inputs.add(files);
            }
            return inputs;
        }
        Workspace touch(){return new Workspace(id,ownerUsername,subjectCode,basePlan,sources,layout,referenceFilename,reference,referenceFiles,createdAt,Instant.now());}
    }
    private final Path root;
    private final SecurityConfig.SubjectAccess access;
    private final Map<String,Workspace> active=new LinkedHashMap<>();
    AgentWorkspaceService(SecurityConfig.SubjectAccess access,@Value("${sheetflow.data-root}") String data){
        this.access=access;
        root=Path.of(data).resolve("agent-workspaces");
    }
    private boolean valid(String id){
        try{return UUID.fromString(id).toString().equals(id);}catch(RuntimeException e){return false;}
    }
    @PostConstruct
    synchronized void init()throws IOException{
        Files.createDirectories(root);
        try(var paths=Files.list(root)){
            for(var p:paths.toList())if(valid(p.getFileName().toString()))FileSystemUtils.deleteRecursively(p);
        }
    }
    private final Set<String> leased=new HashSet<>();
    private final Set<String> retired=new HashSet<>();
    synchronized Workspace lease(Authentication actor,String code,String id)throws IOException{
        var workspace=get(actor,code,id);
        if(!leased.add(id))throw new IllegalArgumentException("工作区仍在计算，请等待或停止上一任务");
        return workspace;
    }
    synchronized void release(String id)throws IOException{
        leased.remove(id);
        if(retired.remove(id))drop(id);
    }
    private void drop(String id)throws IOException{
        if(leased.contains(id)){retired.add(id);return;}
        if(valid(id))FileSystemUtils.deleteRecursively(root.resolve(id));
        active.remove(id);
    }
    @PreDestroy synchronized void close()throws IOException{
        for(var id:List.copyOf(active.keySet()))drop(id);
    }
    @Scheduled(fixedDelay=600_000)
    synchronized void clean()throws IOException{expire(Instant.now());}
    synchronized void expire(Instant now)throws IOException{
        for(var w:List.copyOf(active.values()))if(!w.lastAccessAt.plusSeconds(1800).isAfter(now))drop(w.id);
    }
    synchronized Workspace create(Authentication actor,String code,Plan plan,List<List<Upload>> inputs,byte[] layout,String filename,byte[] ref)throws IOException{
        String owner=access.username(actor);
        int count=0,total=0;
        for(var group:inputs)for(var f:group){
            TabularReader.validate(f.name(),f.bytes().length);
            if(++count>64||(total+=f.bytes().length)>100*1024*1024)throw new IllegalArgumentException("源文件超限");
        }
        if(count==0)throw new IllegalArgumentException("请上传源文件");
        if(layout!=null){
            if(layout.length>5*1024*1024)throw new IllegalArgumentException("版式过大");
            new FlowLayout(layout);
        }
        int references=ref==null?0:ReferenceComparator.read(filename,ref).size();
        clean();
        var own=active.values().stream().filter(w->w.ownerUsername.equals(owner)).toList();
        if(own.size()>=3)drop(own.stream().filter(w->!leased.contains(w.id)).findFirst().orElseThrow(()->new IllegalArgumentException("工作区均在运行")).id);
        if(active.size()>=24)drop(active.keySet().stream().filter(id->!leased.contains(id)).findFirst().orElseThrow(()->new IllegalArgumentException("工作区繁忙")));
        String id=UUID.randomUUID().toString();
        Path dir=Files.createDirectory(root.resolve(id));
        try{
            var sources=new ArrayList<List<Stored>>();
            int index=0;
            for(var group:inputs){
                var files=new ArrayList<Stored>();
                for(var f:group)files.add(new Stored(f.name(),Files.write(dir.resolve("source"+index++),f.bytes()),f.parsed()));
                sources.add(files);
            }
            var w=new Workspace(id,owner,code,plan,sources,layout==null?null:Files.write(dir.resolve("layout"),layout),
                    filename,ref==null?null:Files.write(dir.resolve("reference"),ref),references,Instant.now(),Instant.now());
            active.put(id,w);
            return w;
        }catch(IOException|RuntimeException e){drop(id);throw e;}
    }
    synchronized Workspace get(Authentication actor,String code,String id)throws IOException{
        clean();
        var w=active.get(id);
        if(retired.contains(id)||w==null||!w.ownerUsername.equals(access.username(actor))||!w.subjectCode.equals(code))throw new AccessDeniedException("工作区不可用");
        active.put(id,w.touch());
        return active.get(id);
    }
    synchronized void remove(Authentication actor,String id)throws IOException{
        var w=active.get(id);
        if(w==null||(!w.ownerUsername.equals(access.username(actor))&&!access.isAdmin(actor)))throw new AccessDeniedException("工作区不可用");
        access.requirePublisher(actor,w.subjectCode);
        drop(id);
    }
}
