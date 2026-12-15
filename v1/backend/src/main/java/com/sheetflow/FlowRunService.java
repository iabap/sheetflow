package com.sheetflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/flows/runs")
class FlowRunService {
    private final AuditService audit;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final SecurityConfig.SubjectAccess access;
    private final Path root;
    private final int retentionDays;
    FlowRunService(JdbcTemplate db,ObjectMapper json,SecurityConfig.SubjectAccess access,@Value("${sheetflow.data-root}") String root,
                   @Value("${sheetflow.retention-days:90}") int retentionDays,AuditService audit){
        this.audit=audit;

        this.retentionDays=validDays(retentionDays);
        this.db=db;this.json=json;this.access=access;this.root=Path.of(root).resolve("flow-runs");
    }
    record Template(Long id,String name,int revision,String mode){}
    record Run(String id,String subjectCode,Long templateId,String templateName,int templateRevision,String runMode,
               String createdBy,String createdByName,String[] sourceFiles,String outputFilename,String outputType,
               int fileCount,int rowCount,String serialRuleCode,String serialRange,Instant createdAt){}
    String archive(Authentication actor,String code,Template template,List<String> files,String output,byte[] bytes,
                 int count,int rows,String rule,List<String> numbers)throws IOException{
        Files.createDirectories(root);
        Path temp=Files.createTempFile(root,".export-",".tmp");
        try{
            Files.write(temp,bytes);
            return archiveFile(actor,code,template,files,output,temp,count,rows,rule,numbers);
        }finally{Files.deleteIfExists(temp);}
    }
    String archiveFile(Authentication actor,String code,Template template,List<String> files,String output,Path tempArtifact,
                       int count,int rows,String rule,List<String> numbers)throws IOException{
        if(template.id!=null&&db.queryForList("SELECT id FROM flow_template WHERE id=? FOR UPDATE",Long.class,template.id).isEmpty())
            throw new IllegalArgumentException("模板已删除，请重新选择");
        String id=UUID.randomUUID().toString(),type=output.endsWith(".zip")?"ZIP":"XLSX";
        String key=id+"."+type.toLowerCase(Locale.ROOT);
        String range=numbers.isEmpty()?null:numbers.get(0)+(numbers.size()>1?" ~ "+numbers.get(numbers.size()-1):"");
        db.update("""
                INSERT INTO flow_run(id,subject_code,template_id,template_name,template_revision,run_mode,created_by,created_by_name,
                  source_files_json,output_filename,output_type,file_count,row_count,serial_rule_code,serial_range,artifact_key)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,id,code,template.id,template.name,template.revision,template.mode,access.username(actor),access.displayName(actor),
                json.writeValueAsString(files),output,type,count,rows,rule,range,key);
        Files.createDirectories(root);
        Path target=root.resolve(key);
        Files.move(tempArtifact,target,StandardCopyOption.ATOMIC_MOVE);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCompletion(int status){
                if(status==STATUS_ROLLED_BACK)try{Files.deleteIfExists(target);}
                catch(IOException e){log.warn("无法清理未提交的归档 {}",key,e);}
            }
        });
        return id;
    }
    private String[] sources(String data){
        try{return json.readValue(data,String[].class);}
        catch(IOException e){throw new IllegalStateException("来源文件记录无效",e);}
    }
    record Page(List<Run> items,long total,int page,int size,int totalPages){}
    static LocalDate date(String value){
        if(value.isBlank())return null;
        try{
            if(value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))return LocalDate.parse(value);
        }catch(DateTimeException ignored){}
        throw new IllegalArgumentException("请使用有效日期，格式为 YYYY-MM-DD");
    }
    @org.springframework.transaction.annotation.Transactional(readOnly=true)
    @GetMapping public Page list(Authentication actor,@RequestParam(defaultValue="false") boolean mine,
                               @RequestParam(defaultValue="") String q,@RequestParam(defaultValue="") String mode,
                               @RequestParam(defaultValue="") String from,@RequestParam(defaultValue="") String to,
                               @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){
        page=Math.max(0,page);
        size=Math.max(1,Math.min(size,100));
        LocalDate start=date(from),end=date(to);
        if(start!=null&&end!=null&&start.isAfter(end))throw new IllegalArgumentException("开始日期不能晚于结束日期");
        if(!Set.of("","RUNNER","STUDIO").contains(mode))throw new IllegalArgumentException("请选择有效来源");
        var sql=new StringBuilder(" FROM flow_run WHERE 1=1");
        var args=new ArrayList<Object>();
        if(start!=null){sql.append(" AND created_at>=?");args.add(Timestamp.valueOf(start.atStartOfDay()));}
        if(end!=null){sql.append(" AND created_at<?");args.add(Timestamp.valueOf(end.plusDays(1).atStartOfDay()));}
        if(mine||!access.isAdmin(actor)){sql.append(" AND created_by=?");args.add(access.username(actor));}
        if(!mode.isBlank()){sql.append(" AND run_mode=?");args.add(mode);}
        if(!q.isBlank()){
            sql.append(" AND (template_name LIKE ? OR output_filename LIKE ? OR serial_range LIKE ? OR source_files_json LIKE ?)");
            args.addAll(Collections.nCopies(4,"%"+q.strip()+"%"));
        }
        long total=db.queryForObject("SELECT COUNT(*)"+sql,Long.class,args.toArray());
        args.add(size);args.add((long)page*size);
        var items=db.query("SELECT *"+sql+" ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",(r,i)->new Run(r.getString("id"),r.getString("subject_code"),
                r.getObject("template_id",Long.class),r.getString("template_name"),r.getInt("template_revision"),r.getString("run_mode"),
                r.getString("created_by"),r.getString("created_by_name"),sources(r.getString("source_files_json")),
                r.getString("output_filename"),r.getString("output_type"),r.getInt("file_count"),r.getInt("row_count"),
                r.getString("serial_rule_code"),r.getString("serial_range"),r.getTimestamp("created_at").toInstant()),args.toArray());
        return new Page(items,total,page,size,(int)((total+size-1)/size));
    }
    record Storage(long runCount,long totalBytes,long activeJobCount,int retentionDays,Instant oldestRunAt){}
    record CleanupRequest(com.fasterxml.jackson.databind.JsonNode olderThanDays){}
    record Cleanup(long deletedRuns,int deletedJobs,long freedBytes,Instant cutoff){}
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(FlowRunService.class);

    @GetMapping("/storage")
    Storage storage(Authentication actor)throws IOException{
        access.requireAdmin(actor);
        class Sizes extends SimpleFileVisitor<Path>{
            long bytes;
            @Override public FileVisitResult visitFile(Path path,BasicFileAttributes attrs){
                if(attrs.isRegularFile())bytes+=attrs.size();
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path path,IOException e)throws IOException{
                if(e instanceof NoSuchFileException)return FileVisitResult.CONTINUE;
                throw e;
            }
        }
        var sizes=new Sizes();
        Files.walkFileTree(root,sizes);
        long active=db.queryForObject("SELECT COUNT(*) FROM flow_job WHERE status IN ('QUEUED','RUNNING')",Long.class);
        return db.queryForObject("SELECT COUNT(*),MIN(created_at) FROM flow_run",(r,i)->{
            var first=r.getTimestamp(2);
            return new Storage(r.getLong(1),sizes.bytes,active,retentionDays,first==null?null:first.toInstant());
        });
    }
    @PostMapping("/cleanup")
    Cleanup cleanup(Authentication actor,@RequestBody(required=false) CleanupRequest request){
        access.requireAdmin(actor);
        if(request==null||request.olderThanDays==null||request.olderThanDays.isNull())return auditedCleanup(actor,retentionDays);
        var days=request.olderThanDays;
        if(!days.isIntegralNumber()||!days.canConvertToInt())throw new IllegalArgumentException("请填写整数保留天数");
        return auditedCleanup(actor,days.intValue());
    }
    private Cleanup auditedCleanup(Authentication actor,int days){
        var result=clean(days);
        audit.record(actor,null,"RUN_CLEANUP",null,"days="+days+" runs="+result.deletedRuns+" jobs="+result.deletedJobs);
        return result;
    }
    @Scheduled(cron="0 30 3 * * *")
    void scheduledCleanup(){
        log.info("自动清理过期导出记录 {}",auditedCleanup(null,retentionDays));
    }
    private static int validDays(int days){
        if(days<1||days>3650)throw new IllegalArgumentException("保留天数须为 1 至 3650 天");
        return days;
    }
    private Cleanup clean(int days){
        record Artifact(String id,String key){}
        var cutoff=Instant.now().minus(Duration.ofDays(validDays(days)));
        var stamp=Timestamp.from(cutoff);
        long deleted=0,freed=0;
        while(true){
            var batch=db.query("SELECT id,artifact_key FROM flow_run WHERE created_at<? ORDER BY created_at,id LIMIT 200",
                    (r,i)->new Artifact(r.getString(1),r.getString(2)),stamp);
            for(var item:batch){
                // Only the caller that removed the row owns the artifact, even across concurrent cleanup jobs.
                if(db.update("DELETE FROM flow_run WHERE id=? AND created_at<?",item.id,stamp)==0)continue;
                deleted++;
                freed+=removeArtifact(item.id,item.key);
            }
            if(batch.size()<200)break;
        }
        int jobs=db.update("DELETE FROM flow_job WHERE created_at<? AND status IN ('COMPLETED','FAILED','CANCELLED')",stamp);
        return new Cleanup(deleted,jobs,freed,cutoff);
    }
    private long removeArtifact(String id,String key){
        if(!id.matches("[0-9a-fA-F-]{36}")||!(key.equals(id+".zip")||key.equals(id+".xlsx"))||Files.isSymbolicLink(root)){
            log.warn("跳过无效归档路径，记录 {}",id);
            return 0;
        }
        try{
            Path file=root.resolve(key);
            var attrs=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(!attrs.isRegularFile())throw new IOException("归档不是普通文件");
            Files.delete(file);
            return attrs.size();
        }catch(IOException|SecurityException e){
            log.warn("归档文件缺失或无法移除，记录 {} ({})",id,e.getClass().getSimpleName());
            return 0;
        }
    }
    @GetMapping("/{id}/download") ResponseEntity<FileSystemResource> download(Authentication actor,@PathVariable UUID id){
        return db.query("SELECT * FROM flow_run WHERE id=? AND (created_by=? OR ?=TRUE)",(r,i)->{
            boolean zip=r.getString("output_type").equals("ZIP");
            String key=id+(zip?".zip":".xlsx");
            var file=root.resolve(key);
            if(!key.equals(r.getString("artifact_key"))||!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            if(!access.username(actor).equals(r.getString("created_by")))
                audit.record(actor,r.getString("subject_code"),"RUN_DOWNLOAD_OTHER",id.toString(),"");
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .contentType(MediaType.parseMediaType(zip?"application/zip":"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(r.getString("output_filename"),
                            StandardCharsets.UTF_8).build().toString()).body(new FileSystemResource(file));
        },id.toString(),access.username(actor),access.isAdmin(actor)).stream().findFirst()
                .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
