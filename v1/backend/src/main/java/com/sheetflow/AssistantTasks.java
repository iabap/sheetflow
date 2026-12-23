package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.*;
import java.io.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** A disconnected browser can reattach to its own last progress or final proposal. */
@RestController
@RequestMapping("/api/flows/agent/tasks")
class AssistantTasks {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final SecretBox secrets;
    private final SecurityConfig.SubjectAccess access;
    private final AgentWorkspaceService workspaces;
    private final FlowAssistant assistant;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private record Prepared(String workspace,JsonNode layout,JsonNode sources,long model,AgentTools.Preparation analysis,long expires){}
    private final Map<String,Prepared> prepared=Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String,Thread> running=new ConcurrentHashMap<>();
    private final Map<String,Queue<String>> notes=new ConcurrentHashMap<>();

    AssistantTasks(JdbcTemplate db,ObjectMapper json,SecretBox secrets,SecurityConfig.SubjectAccess access,
                   AgentWorkspaceService workspaces,FlowAssistant assistant){
        this.db=db;this.json=json;this.secrets=secrets;this.access=access;
        this.workspaces=workspaces;this.assistant=assistant;
    }

    @PostConstruct void recover(){
        db.update("UPDATE assistant_task SET status='paused' WHERE status='running'");
    }
    @PreDestroy void stop(){worker.shutdownNow();}
    @Scheduled(fixedDelay=3600000) void expire(){
        prepared.values().removeIf(value->value.expires()<System.nanoTime());
        db.update("DELETE FROM assistant_task WHERE status<>'running' AND updated_at<?",
                Timestamp.from(Instant.now().minus(Duration.ofDays(7))));
    }
    @PostMapping synchronized Object start(Authentication actor,@RequestParam String code,@RequestBody JsonNode request)throws IOException{
        access.requirePublisher(actor,code);
        String owner=access.actorId(actor);
        if(!notes.isEmpty())throw new IllegalArgumentException("助手正在处理任务，请稍后重试");
        var state=request.path("state");
        String id=UUID.randomUUID().toString();
        var prior=json.createObjectNode();
        if(state.hasNonNull("previousTask")){
            String previous=state.path("previousTask").asText();
            var exists=db.queryForObject("SELECT COUNT(*) FROM assistant_task WHERE id=? AND actor=? AND subject_code=?",
                    Integer.class,previous,owner,code);
            if(exists!=null&&exists>0)prior.setAll(read(actor,code,previous));
        }
        if("running".equals(prior.path("status").asText()))throw new IllegalArgumentException("上一轮尚未结束");
        var workspace=workspaces.lease(actor,code,state.path("workspaceId").asText());
        var queue=new ArrayBlockingQueue<String>(8);
        for(var note:state.path("resumedNotes")){
            if(note.isTextual()&&note.asText().length()<=2500)queue.offer(note.asText());
        }
        try{
            db.update("INSERT INTO assistant_task(id,actor,subject_code,status) VALUES(?,?,?,'running')",id,owner,code);
            notes.put(id,queue);
            worker.execute(()->execute(id,owner,workspace,request,queue,prior));
        }catch(RuntimeException error){
            notes.remove(id);
            workspaces.release(workspace.id());
            throw error;
        }
        return Map.of("id",id);
    }
    private void execute(String id,String owner,AgentWorkspaceService.Workspace workspace,JsonNode request,Queue<String> queue,JsonNode prior){
        running.put(id,Thread.currentThread());
        try{
            if(!"running".equals(db.queryForObject("SELECT status FROM assistant_task WHERE id=?",String.class,id)))return;
            var state=request.path("state");
            var previous=prepared.get(state.path("previousTask").asText());
            boolean reuse=prior.has("status")&&previous!=null&&previous.expires()>System.nanoTime()
                    &&previous.model()==state.path("modelId").asLong()&&previous.workspace().equals(workspace.id())&&previous.layout().equals(state.path("layout"))
                    &&previous.sources().equals(state.at("/plan/sources"));
            assistant.stream(request,workspace,owner,new FlowAssistant.Sink(){
                public JsonNode previousDesign(){return prior.at("/state/proposal/design");}
                public AgentTools.Preparation prepared(){
                    if(!reuse)return null;
                    remember(previous.analysis());
                    return previous.analysis();
                }
                public void remember(AgentTools.Preparation analysis){
                    synchronized(prepared){
                        if(prepared.size()>=8)prepared.remove(prepared.keySet().iterator().next());
                        prepared.put(id,new Prepared(workspace.id(),state.path("layout"),state.at("/plan/sources"),state.path("modelId").asLong(),analysis,
                                System.nanoTime()+TimeUnit.MINUTES.toNanos(30)));
                    }
                }
                public void restoreBudget(TokenBudget budget){
                    boolean extend=request.at("/state/extendBudget").asBoolean()
                            &&"token_budget".equals(prior.at("/state/proposal/pauseReason").asText());
                    budget.resume(prior.at("/state/usage"),extend);
                }
                public void saveProgress(ObjectNode progress){
                    db.update("UPDATE assistant_task SET resume_data=? WHERE id=? AND status='running'",secrets.encrypt(progress.toString()),id);
                }
                public Queue<String> notes(){return queue;}
                public void write(String chunk)throws IOException{
                    for(String line:chunk.split("\n")){
                        if(!line.startsWith("data: "))continue;
                        var snapshot=json.readTree(line.substring(6)).get("snapshot");
                        if(snapshot==null)continue;
                        var proposal=snapshot.get("proposal");
                        String status=proposal==null?"running":proposal.has("questions")&&!proposal.path("questions").isEmpty()?
                                "waiting":proposal.has("mode")?"completed":"paused";
                        if(db.update("UPDATE assistant_task SET status=?,snapshot=?,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='running'",
                                status,secrets.encrypt(snapshot.toString()),id)==0)throw new IOException("stopped");
                    }
                }
            });
        }catch(IOException|RuntimeException failure){
            org.slf4j.LoggerFactory.getLogger(AssistantTasks.class).warn("Assistant task interrupted: {}",failure.getClass().getSimpleName());
        }finally{
            running.remove(id);
            Thread.interrupted();
            try{
                db.update("UPDATE assistant_task SET status='paused' WHERE id=? AND status='running'",id);
            }finally{
                try{workspaces.release(workspace.id());}catch(IOException ignored){/* idle cleanup retries */}
                notes.remove(id);
            }
        }
    }
    @GetMapping("/{id}") ObjectNode read(Authentication actor,@RequestParam String code,@PathVariable String id){
        access.requirePublisher(actor,code);
        var rows=db.query("SELECT status,snapshot,resume_data FROM assistant_task WHERE id=? AND actor=? AND subject_code=?",
                (rs,n)->{
                    var result=json.createObjectNode().put("status",rs.getString(1));
                    String stored=secrets.decrypt(rs.getString(2));
                    if(stored!=null)try{result.set("state",json.readTree(stored));}
                    catch(IOException e){throw new IllegalStateException("任务记录损坏",e);}
                    if("paused".equals(rs.getString(1))&&rs.getString(3)!=null){
                        try{result.set("resume",json.readTree(secrets.decrypt(rs.getString(3))));}
                        catch(IOException e){throw new IllegalStateException("进度记录损坏",e);}
                    }
                    return result;
                },id,access.actorId(actor),code);
        if(rows.isEmpty())throw new AccessDeniedException("任务不可用");
        return rows.get(0);
    }
    @PostMapping("/{id}/note") Object note(Authentication actor,@RequestParam String code,@PathVariable String id,@RequestBody JsonNode body){
        var state=read(actor,code,id);
        var queue=notes.get(id);
        String text=body.path("text").asText("").strip();
        if(!"running".equals(state.path("status").asText())||queue==null||text.isEmpty()||text.length()>2500||!queue.offer(text))
            throw new IllegalArgumentException("无法追加，请保留要求并在下一轮发送");
        return Map.of("queued",true);
    }
    @DeleteMapping("/{id}") Object pause(Authentication actor,@RequestParam String code,@PathVariable String id){
        access.requirePublisher(actor,code);
        if(db.update("UPDATE assistant_task SET status='paused' WHERE id=? AND actor=? AND subject_code=? AND status='running'",
                id,access.actorId(actor),code)==1){
            var thread=running.get(id);
            if(thread!=null)thread.interrupt();
        }
        return Map.of("paused",true);
    }
}
