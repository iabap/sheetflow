package com.sheetflow;

import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.RuntimeOverrides.Overrides;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
@DependsOnDatabaseInitialization
class FlowJobService {
    record Job(String id,String subjectCode,Long templateId,String templateName,int templateRevision,String runMode,
               String createdBy,String createdByName,String status,String phase,int progressDone,int progressTotal,
               String progressMessage,String runId,String outputFilename,String errorMessage,
               Instant createdAt,Instant updatedAt,Instant finishedAt){}
    private static final RowMapper<Job> READ=(r,i)->new Job(r.getString("id"),r.getString("subject_code"),
            r.getObject("template_id",Long.class),r.getString("template_name"),r.getInt("template_revision"),
            r.getString("run_mode"),r.getString("created_by"),r.getString("created_by_name"),r.getString("status"),
            r.getString("phase"),r.getInt("progress_done"),r.getInt("progress_total"),r.getString("progress_message"),
            r.getString("run_id"),r.getString("output_filename"),r.getString("error_message"),
            r.getTimestamp("created_at").toInstant(),r.getTimestamp("updated_at").toInstant(),
            r.getTimestamp("finished_at")==null?null:r.getTimestamp("finished_at").toInstant());
    private static final String ACTIVE=" AND status IN ('QUEUED','RUNNING')";
    private static final String FINISH="updated_at=CURRENT_TIMESTAMP(6),finished_at=CURRENT_TIMESTAMP(6)";
    private static final String FULL="后台导出队列已满，请稍后再试";
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(2,4,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32));
    private final Map<String,Task> tasks=new ConcurrentHashMap<>();
    private final JdbcTemplate db;
    private final SecurityConfig.SubjectAccess access;
    private final FlowRunService runs;
    private final SerialService serials;
    private final Path root;
    private final TransactionTemplate transaction,independent;

    FlowJobService(JdbcTemplate db,SecurityConfig.SubjectAccess access,FlowRunService runs,SerialService serials,
                   PlatformTransactionManager manager,@Value("${sheetflow.data-root}") String root){
        this.db=db;this.access=access;this.runs=runs;this.serials=serials;
        this.root=Path.of(root).resolve("flow-jobs");
        transaction=new TransactionTemplate(manager);
        independent=new TransactionTemplate(manager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @PostConstruct void recover()throws IOException{
        db.update("UPDATE flow_job SET status='FAILED',phase='失败',error_message='服务已重启，请重新提交导出',"+FINISH+
                " WHERE status IN ('QUEUED','RUNNING')");
        if(Files.isDirectory(root))try(var dirs=Files.list(root)){
            dirs.filter(p->p.getFileName().toString().matches("[a-f0-9-]{36}")).forEach(this::cleanup);
        }
    }
    @PreDestroy void shutdown(){
        workers.shutdown();
        tasks.values().forEach(Task::cancel);
        try{if(!workers.awaitTermination(15,TimeUnit.SECONDS))workers.shutdownNow();}
        catch(InterruptedException e){workers.shutdownNow();Thread.currentThread().interrupt();}
    }
    private void cleanup(Path dir){
        try(var paths=Files.walk(dir)){
            for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
        }catch(NoSuchFileException ignored){}
        catch(IOException e){LoggerFactory.getLogger(getClass()).warn("无法清理导出任务 {}",dir.getFileName(),e);}
    }
    List<Job> list(Authentication actor){
        return db.query("SELECT * FROM flow_job WHERE created_by=? OR ?=TRUE ORDER BY created_at DESC LIMIT 30",
                READ,access.username(actor),access.isAdmin(actor));
    }
    Job get(Authentication actor,String id){
        return db.query("SELECT * FROM flow_job WHERE id=? AND (created_by=? OR ?=TRUE)",READ,id,
                access.username(actor),access.isAdmin(actor)).stream().findFirst()
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    Job cancel(Authentication actor,String id){
        Job job=get(actor,id);
        Task task=tasks.get(job.id());
        if(task!=null)task.cancel();
        return get(actor,id);
    }
    Job submit(Authentication actor,String code,FlowRunService.Template template,Plan plan,
               List<List<MultipartFile>> files,byte[] layout,String filename)throws IOException{
        return submit(actor,code,template,plan,files,layout,filename,Overrides.EMPTY);
    }
    Job submit(Authentication actor,String code,FlowRunService.Template template,Plan plan,
               List<List<MultipartFile>> files,byte[] layout,String filename,Overrides rules)throws IOException{
        String id=UUID.randomUUID().toString();
        Path dir=Files.createDirectories(root.resolve(id));
        boolean submitted=false;
        try{
            var sources=new ArrayList<List<SourceFile>>();
            int n=0;
            for(var group:files){
                var stored=new ArrayList<SourceFile>();
                for(var file:group){
                    Path path=dir.resolve("source-"+n++);
                    try(var input=file.getInputStream()){Files.copy(input,path);}
                    stored.add(new SourceFile(file.getOriginalFilename(),path,FlowFileStore.parsed(file)));
                }
                sources.add(stored);
            }
            if(layout!=null)Files.write(dir.resolve("layout.xlsx"),layout);
            db.update("""
                    INSERT INTO flow_job(id,subject_code,template_id,template_name,template_revision,run_mode,
                      created_by,created_by_name,status,phase,progress_message)
                    VALUES(?,?,?,?,?,?,?,?,'QUEUED','排队中','等待后台处理')
                    """,id,code,template.id(),template.name(),template.revision(),template.mode(),access.username(actor),access.displayName(actor));
            Job queued=get(actor,id);
            var task=new Task(queued,actor,plan,sources,filename,rules);
            tasks.put(id,task);
            try{workers.execute(task.future);}
            catch(RejectedExecutionException rejected){
                tasks.remove(id);
                db.update("DELETE FROM flow_job WHERE id=?",id);
                throw new IllegalArgumentException(FULL);
            }
            submitted=true;
            return queued;
        }finally{if(!submitted)cleanup(dir);}
    }

    private record SourceFile(String name,Path path,com.sheetflow.excel.ParsedSource parsed){}
    private final class Task {
        private final Job job;
        private final Authentication actor;
        private final Plan plan;
        private final Overrides rules;
        private final List<List<SourceFile>> sources;
        private final String output;
        private final Path dir;
        private final AtomicBoolean cancelled=new AtomicBoolean();
        private final FutureTask<Void> future=new FutureTask<>(this::execute,null);
        private long lastUpdate;

        Task(Job job,Authentication actor,Plan plan,List<List<SourceFile>> sources,String filename,Overrides rules){
            this.rules=rules;
            this.job=job;this.actor=actor;this.plan=plan;this.sources=sources;
            output=filename+(plan.split()==null?".xlsx":".zip");
            dir=root.resolve(job.id());
        }
        void cancel(){
            // The conditional write arbitrates cancellation against the worker's final commit.
            if(db.update("UPDATE flow_job SET status='CANCELLED',phase='已取消',progress_message='已取消导出',"+FINISH+
                    " WHERE id=?"+ACTIVE,job.id())==0)return;
            cancelled.set(true);
            if(workers.remove(future)){
                future.cancel(true);
                finish();
            }
        }
        private void finish(){
            cleanup(dir);
            tasks.remove(job.id(),this);
        }
        private void check(){
            if(cancelled.get())throw new CancellationException();
        }
        private void progress(String phase,int done,int total,String message){
            check();
            // A second connection makes milestones visible while serials remain uncommitted.
            independent.executeWithoutResult(tx->{
                int changed=db.update("""
                        UPDATE flow_job SET status='RUNNING',phase=?,progress_done=?,progress_total=?,
                         progress_message=?,updated_at=CURRENT_TIMESTAMP(6) WHERE id=?
                        """+ACTIVE,phase,done,total,message,job.id());
                if(changed==0)throw new CancellationException();
            });
            lastUpdate=System.nanoTime();
        }
        private void execute(){
            try{
                progress("读取数据",0,0,"正在读取源文件");
                var inputs=new ArrayList<List<Upload>>();
                for(var group:sources){
                    var files=new ArrayList<Upload>();
                    for(var source:group){
                        check();
                        files.add(new Upload(source.name(),Files.readAllBytes(source.path()),source.parsed()));
                    }
                    inputs.add(files);
                }
                Path path=dir.resolve("layout.xlsx");
                var layout=Files.exists(path)?new FlowLayout(Files.readAllBytes(path)):null;
                var engine=new FlowEngine(cancelled::get,rules);
                var result=engine.run(plan,inputs,()->progress("执行加工",0,0,"正在处理数据"));
                if(result.error()!=null)throw new IllegalArgumentException(result.error());
                inputs.clear();
                check();
                int rows=result.outputs().stream().mapToInt(Sample::count).sum();
                transaction.executeWithoutResult(tx->{
                    try{generate(engine,layout,rows);}
                    catch(IOException e){throw new UncheckedIOException(e);}
                });
            }catch(CancellationException ignored){
                // The cancellation endpoint has already persisted the terminal state.
            }catch(Exception e){
                String message=e instanceof IllegalArgumentException?e.getMessage():"导出失败，请检查源文件和模板后重试";
                if(message!=null&&message.length()>1000)message=message.substring(0,1000);
                db.update("UPDATE flow_job SET status='FAILED',phase='失败',progress_message='',error_message=?,"+FINISH+
                        " WHERE id=?"+ACTIVE,message,job.id());
            }finally{finish();}
        }
        private List<String> allocate(int count){
            check();
            return plan.activeRule()==null?List.of():serials.allocate(plan.activeRule(),count);
        }
        private void generate(FlowEngine engine,FlowLayout layout,int rows)throws IOException{
            Path artifact=dir.resolve("output.tmp");
            int count;
            List<String> numbers;
            if(plan.split()==null){
                count=1;
                progress("生成文件",0,0,"正在写入 Excel");
                numbers=allocate(1);
                if(!numbers.isEmpty())engine.serial(numbers.get(0));
                try(var out=Files.newOutputStream(artifact)){
                    if(layout==null)engine.exportTo(out);
                    else layout.fillTo(engine,plan.bindings(),out);
                }
            }else{
                var batch=new FlowBatch(engine,plan,layout,this::allocate);
                count=batch.size();
                numbers=batch.numbers();
                progress("生成文件",0,count,"正在生成第 1 / "+count+" 份文件");
                batch.archiveTo(artifact,(done,total,file)->{
                    if(done<total&&(done%5==0||System.nanoTime()-lastUpdate>=300_000_000L))
                        progress("生成文件",done,total,"正在生成第 "+(done+1)+" / "+total+" 份文件");
                },cancelled::get);
            }
            progress("打包归档",count,count,"正在保存运行记录");
            var files=sources.stream().flatMap(List::stream).map(SourceFile::name).toList();
            var template=new FlowRunService.Template(job.templateId(),job.templateName(),job.templateRevision(),job.runMode());
            String run=runs.archiveFile(actor,job.subjectCode(),template,files,output,artifact,count,rows,plan.activeRule(),numbers);
            if(db.update("UPDATE flow_job SET status='COMPLETED',phase='已完成',progress_message='导出完成',run_id=?,output_filename=?,"+
                    FINISH+" WHERE id=? AND status='RUNNING'",run,output,job.id())!=1)throw new CancellationException();
        }
    }
}
