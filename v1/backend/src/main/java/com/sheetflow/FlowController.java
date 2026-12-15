package com.sheetflow;

import com.sheetflow.excel.TabularReader;
import com.sheetflow.excel.FlowEngine;
import com.sheetflow.excel.RuntimeOverrides;
import com.sheetflow.excel.RuntimeOverrides.Overrides;
import com.sheetflow.excel.FlowDataInspector;
import com.sheetflow.excel.FlowDiagnosisWorkbook;
import com.sheetflow.excel.FlowBatch;
import com.sheetflow.excel.FlowStatementExample;
import com.sheetflow.excel.FlowMasterExample;
import com.sheetflow.excel.FlowLayout;
import com.sheetflow.excel.FlowEngine.*;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.security.access.AccessDeniedException;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/flows")
class FlowController {
    private final SecurityConfig.SubjectAccess access;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final FlowAssistant assistant;
    private final SerialService serials;
    private final FlowRunService runs;
    private final FlowJobService jobs;
    private static final String VISIBLE=" AND (f.visibility='SHARED' OR f.created_by=? OR ?=TRUE)";
    private static final String TEMPLATES="""
            SELECT f.id,f.name,f.revision,f.layout_xlsx IS NOT NULL AS has_layout,f.created_by,f.created_at,f.definition,
                   f.archived,f.visibility,f.description,f.change_note,COALESCE(u.display_name,f.created_by) AS creator
              FROM flow_template f JOIN subject s ON f.subject_id=s.id LEFT JOIN app_user u ON u.username=f.created_by
             WHERE s.code=?
            """+VISIBLE;
    private static final MediaType XLSX=MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    FlowController(SecurityConfig.SubjectAccess access, JdbcTemplate db, ObjectMapper mapper, FlowAssistant assistant,SerialService serials,FlowRunService runs,FlowJobService jobs) {
        this.jobs=jobs;
        this.serials=serials;this.runs=runs;
        this.access=access;
        this.db=db;
        this.json=mapper.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.assistant=assistant;
    }
    private static void check(boolean ok,String message) {
        if(!ok)throw new IllegalArgumentException(message);
    }
    @GetMapping
    Object list(Authentication actor,@RequestParam String code,@RequestParam(defaultValue="false") boolean includeArchived) {
        access.requirePublisher(actor,code);
        return db.query(TEMPLATES+(includeArchived?"":" AND f.archived=FALSE")+" ORDER BY f.id DESC",(r,i)->Map.ofEntries(
                Map.entry("archived",r.getBoolean("archived")),Map.entry("name",r.getString("name")),Map.entry("revision",r.getInt("revision")),Map.entry("definition",r.getString("definition")),
                Map.entry("id",r.getLong("id")),Map.entry("hasLayout",r.getBoolean("has_layout")),Map.entry("createdBy",r.getString("created_by")),
                Map.entry("createdByName",r.getString("creator")),Map.entry("createdAt",r.getTimestamp("created_at").toInstant()),
                Map.entry("visibility",r.getString("visibility")),Map.entry("description",r.getString("description")),
                Map.entry("changeNote",r.getString("change_note"))),
                code,access.username(actor),access.isAdmin(actor));
    }
    private void requireMember(Authentication actor,String code) {
        if(!access.canSeeProfile(actor,code))throw new AccessDeniedException("无该主体模板使用权限");
    }
    record RunnableFlow(long id,String name,int revision,boolean hasLayout,String createdBy,java.time.Instant createdAt,
                        String instructions,List<Source> sources,int stepCount,int outputCount,int bindingCount,
                        boolean split,String splitField,String createdByName,String visibility,String description,String changeNote,String serialRule,boolean archived) {}
    @GetMapping("/runnable")
    List<RunnableFlow> runnable(Authentication actor,@RequestParam String code,@RequestParam(defaultValue="false") boolean includeArchived) {
        requireMember(actor,code);
        return db.query(TEMPLATES+(includeArchived?"":" AND f.archived=FALSE")+" ORDER BY f.name ASC,f.revision DESC",(r,i)->{
            var plan=readPlan(r.getString("definition"));
            return new RunnableFlow(r.getLong("id"),r.getString("name"),r.getInt("revision"),r.getBoolean("has_layout"),
                    r.getString("created_by"),r.getTimestamp("created_at").toInstant(),Objects.toString(plan.instructions(),""),
                    plan.sources(),plan.steps().size(),plan.outputs().size(),plan.bindings()==null?0:plan.bindings().size(),
                    plan.split()!=null,plan.split()==null?"":plan.split().field(),r.getString("creator"),r.getString("visibility"),r.getString("description"),r.getString("change_note"),plan.activeRule(),r.getBoolean("archived"));
        },code,access.username(actor),access.isAdmin(actor));
    }
    private record SavedFlow(Plan plan,byte[] layout,String safeName,FlowRunService.Template info) {
        String filename(){return safeName+"_v"+info.revision();}
        FlowLayout template() {
            if(layout==null)return null;
            try{return new FlowLayout(layout);}
            catch(IOException ex){throw new IllegalArgumentException("模板版式无法读取");}
        }
    }
    private SavedFlow saved(Authentication actor,String code,long id,MultiValueMap<String,MultipartFile> files) {
        requireMember(actor,code);
        check(!files.containsKey("layout"),"运行时不能替换已保存的版式");
        var found=db.query("""
                SELECT f.name,f.revision,f.definition,f.layout_xlsx,f.archived
                FROM flow_template f JOIN subject s ON f.subject_id=s.id WHERE s.code=? AND f.id=?
                """+VISIBLE,(r,i)->{
            check(!r.getBoolean("archived"),"该模板已归档，请先恢复后再运行");
            String name=r.getString("name").replaceAll("[\\p{Cc}\\p{Cf}<>:\"/\\\\|?*]","_");
            return new SavedFlow(readPlan(r.getString("definition")),r.getBytes("layout_xlsx"),name,
                    new FlowRunService.Template(id,r.getString("name"),r.getInt("revision"),"RUNNER"));
        },code,id,access.username(actor),access.isAdmin(actor));
        check(found.size()==1,"未找到已保存的模板版本");
        return found.get(0);
    }
    @PostMapping("/run/{id}/trial")
    Object runTrial(Authentication actor,@RequestParam String code,@PathVariable long id,
                    @RequestParam(required=false) String overrides,
                    @RequestParam(defaultValue="0") int previewIndex,
                    @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        var flow=saved(actor,code,id,files);
        return preview(new FlowEngine(RuntimeOverrides.parse(json,overrides,flow.plan())),flow.plan(),uploads(flow.plan(),files),previewIndex,flow::template);
    }
    @PostMapping("/run/{id}/diagnose")
    Object diagnose(Authentication actor,@RequestParam String code,@PathVariable long id,
                    @RequestParam(required=false) String overrides,
                    @RequestParam(required=false) Long modelId,
                    @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        var flow=saved(actor,code,id,files);
        return assistant.diagnose(inspectRun(flow,files,overrides,false),modelId);
    }
    private FlowDataInspector.Inspection inspectRun(SavedFlow flow,MultiValueMap<String,MultipartFile> files,
                                                    String overrides,boolean full)throws IOException{
        var rules=RuntimeOverrides.parse(json,overrides,flow.plan());
        var inputs=uploads(flow.plan(),files);
        var engine=FlowEngine.forInspection(rules);
        var result=preview(engine,flow.plan(),inputs,0,flow::template);
        return full?FlowDataInspector.inspectFull(flow.plan(),flow.layout()!=null,inputs,engine,result,rules)
                :FlowDataInspector.inspect(flow.plan(),flow.layout()!=null,inputs,engine,result,rules);
    }
    @PostMapping("/run/{id}/diagnose/export")
    void exportDiagnosis(Authentication actor,@RequestParam String code,@PathVariable long id,
                         @RequestParam(required=false) String overrides,
                         @RequestParam MultiValueMap<String,MultipartFile> files,
                         jakarta.servlet.http.HttpServletResponse response)throws IOException{
        var flow=saved(actor,code,id,files);
        var report=inspectRun(flow,files,overrides,true).local();
        var info=flow.info();
        String filename="体检核对清单_"+flow.safeName()+".xlsx";
        response.setContentType(XLSX.toString());
        response.setHeader(HttpHeaders.CACHE_CONTROL,"no-store");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(filename,StandardCharsets.UTF_8).build().toString());
        FlowDiagnosisWorkbook.write(response.getOutputStream(),info.name(),info.revision(),report);
    }
    @PostMapping("/run/{id}/export")
    @Transactional(rollbackFor=Exception.class)
    public ResponseEntity<byte[]> runExport(Authentication actor,@RequestParam String code,@PathVariable long id,
                    @RequestParam(required=false) String overrides,
                                      @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        var flow=saved(actor,code,id,files);
        return generate(actor,code,flow.info(),flow.plan(),files,flow::template,flow.filename(),RuntimeOverrides.parse(json,overrides,flow.plan()));
    }
    @GetMapping("/run/{id}/layout")
    ResponseEntity<byte[]> runLayout(Authentication actor,@RequestParam String code,@PathVariable long id) {
        requireMember(actor,code);
        return reference(actor,code,id);
    }
    @PostMapping("/inspect")
    Object inspect(Authentication actor,@RequestParam String code,@RequestParam MultipartFile file,
                   @RequestParam(required=false) Integer sheetIndex,@RequestParam(required=false) Integer header) {
        access.requirePublisher(actor,code);
        String name=file.getOriginalFilename();
        TabularReader.validate(name,file.getSize());
        try{return FlowEngine.inspect(new Upload(name,file.getBytes()),sheetIndex,header);}
        catch(IOException e){throw new IllegalArgumentException("无法读取 "+name+"，请检查文件格式和工作表内容");}
    }
    @PostMapping("/layout")
    Object inspectLayout(Authentication actor,@RequestParam String code,@RequestParam MultipartFile layout) {
        access.requirePublisher(actor,code);
        validateLayout(layout);
        try {
            return FlowLayout.inspect(layout.getBytes());
        } catch (IOException | RuntimeException ex) {
            throw new IllegalArgumentException("无法读取模板。请使用普通 .xlsx，移除宏、外链和嵌入对象后重试");
        }
    }
    @GetMapping("/layout/{id}")
    ResponseEntity<byte[]> loadLayout(Authentication actor,@RequestParam String code,@PathVariable long id) {
        access.requirePublisher(actor,code);
        return reference(actor,code,id);
    }
    private ResponseEntity<byte[]> reference(Authentication actor,String code,long id) {
        var layouts=db.query("SELECT f.layout_xlsx FROM flow_template f JOIN subject s ON f.subject_id=s.id WHERE s.code=? AND f.id=? AND f.layout_xlsx IS NOT NULL"+VISIBLE,
                (r,i)->r.getBytes(1),code,id,access.username(actor),access.isAdmin(actor));
        check(layouts.size()==1,"未找到已保存的 Excel 模板");
        return xlsx(layouts.get(0),"已保存版式.xlsx");
    }
    private static void validateLayout(MultipartFile file){
        String name=file.getOriginalFilename();
        check(name!=null&&name.toLowerCase(Locale.ROOT).endsWith(".xlsx")&&!file.isEmpty()&&file.getSize()<=5L*1024*1024,
                "请选择不超过 5 MB 的非空 .xlsx 版式");
    }
    private FlowLayout layout(MultiValueMap<String,MultipartFile> files,Plan plan) {
        if(!files.containsKey("layout")){
            check(plan.bindings()==null || plan.bindings().isEmpty(),"请上传标注对应的 Excel 模板");
            return null;
        }
        var list=files.get("layout");
        check(list.size()==1 && !list.get(0).isEmpty(),"请选择一份 Excel 模板");
        validateLayout(list.get(0));
        try{return new FlowLayout(list.get(0).getBytes());}
        catch(IOException ex){throw new IllegalArgumentException("模板版式无法读取");}
    }
    private Plan parse(String plan) {
        check(plan.length()<=32000,"方案过长，请精简配置");
        return readPlan(plan);
    }
    // MySQL normalizes JSON whitespace, so the input size limit only applies before storage.
    private Plan readPlan(String plan) {
        try{return json.readValue(plan,Plan.class);}
        catch(IOException ex){throw new IllegalArgumentException("模板字段或类型无效，请检查配置");}
    }
    private Preview process(FlowEngine engine,Plan plan,MultiValueMap<String,MultipartFile> files) throws IOException {
        return engine.run(plan,uploads(plan,files));
    }
    private List<List<Upload>> uploads(Plan plan,MultiValueMap<String,MultipartFile> files) throws IOException {
        var inputs=new ArrayList<List<Upload>>();
        for(var group:validated(plan,files)){
            var data=new ArrayList<Upload>();
            for(var file:group)data.add(new Upload(file.getOriginalFilename(),file.getBytes()));
            inputs.add(data);
        }
        return inputs;
    }
    private List<List<MultipartFile>> validated(Plan plan,MultiValueMap<String,MultipartFile> files){
        check(plan!=null && plan.sources()!=null && !plan.sources().isEmpty() && plan.sources().size()<=16,"请指定 1–16 个数据源");
        check(plan.steps()!=null&&plan.steps().size()<=40&&plan.outputs()!=null&&plan.outputs().size()<=8,"最多 40 步、8 张输出表");
        var inputs=new ArrayList<List<MultipartFile>>();
        int count=0;
        long size=0;
        for(int i=0;i<plan.sources().size();i++){
            var group=files.getOrDefault("source"+i,List.of());
            for(var file:group){
                TabularReader.validate(file.getOriginalFilename(),file.getSize());
                check(++count<=TabularReader.MAX_FILES,"最多 64 份文件");
                size+=file.getSize();
                check(size<=TabularReader.MAX_BATCH_BYTES,"文件合计最多 100 MB");
            }
            inputs.add(group);
        }
        check(count+files.getOrDefault("layout",List.of()).size()==files.values().stream().mapToInt(List::size).sum(),"有文件未分配到数据源");
        return inputs;
    }
    @PostMapping("/trial")
    Object trial(Authentication actor,@RequestParam String code,@RequestParam String plan,
                 @RequestParam(defaultValue="0") int previewIndex,
                 @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        access.requirePublisher(actor,code);
        var config=parse(plan);
        return preview(config,files,previewIndex,()->layout(files,config));
    }
    private Object preview(Plan config,MultiValueMap<String,MultipartFile> files,int previewIndex,Supplier<FlowLayout> layout) throws IOException {
        return preview(new FlowEngine(),config,uploads(config,files),previewIndex,layout);
    }
    private TrialResult preview(FlowEngine engine,Plan config,List<List<Upload>> inputs,int previewIndex,Supplier<FlowLayout> layout) {
        var result=engine.run(config,inputs);
        if(result.error()!=null)return result;
        try {
            var template=layout.get();
            if(config.split()!=null)return new FlowBatch(engine,config,template,n->numbers(config,n,false)).preview(result,previewIndex);
            setSerial(engine,numbers(config,1,false));
            if(template==null)return new Preview(result.stages(),result.outputs(),null,engine.outputView());
            if(config.bindings()==null || config.bindings().isEmpty())return result;
            return new Preview(result.stages(),result.outputs(),null,template.preview(engine,config.bindings()));
        } catch (IllegalArgumentException e){
            return new Preview(result.stages(),result.outputs(),e.getMessage(),null);
        } catch (IOException | RuntimeException e){
            return new Preview(result.stages(),result.outputs(),"模板填充失败，请检查标注、公式和合并区域",null);
        }
    }
    private List<String> numbers(Plan plan,int count,boolean consume){
        if(plan.activeRule()==null)return List.of();
        return consume?serials.allocate(plan.activeRule(),count):serials.preview(plan.activeRule(),count);
    }
    private void setSerial(FlowEngine engine,List<String> numbers){
        if(!numbers.isEmpty())engine.serial(numbers.get(0));
    }
    @PostMapping("/export")
    @Transactional(rollbackFor=Exception.class)
    public ResponseEntity<byte[]> export(Authentication actor,@RequestParam String code,@RequestParam String plan,
                                   @RequestParam(defaultValue="未命名模板") String name,@RequestParam(required=false) Long templateId,
                                   @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        access.requirePublisher(actor,code);
        var config=parse(plan);
        var info=studioTemplate(actor,code,name,templateId);
        return generate(actor,code,info,config,files,()->layout(files,config),config.split()==null?"加工结果":"批量导出",Overrides.EMPTY);
    }
    private FlowRunService.Template studioTemplate(Authentication actor,String code,String name,Long templateId){
        check(name.length()<=80,"模板名过长");
        var info=new FlowRunService.Template(null,name,0,"STUDIO");
        if(templateId!=null){
            var row=db.query(TEMPLATES+" AND f.archived=FALSE AND f.id=?",(r,i)->new FlowRunService.Template(templateId,r.getString("name"),
                    r.getInt("revision"),"STUDIO"),code,access.username(actor),access.isAdmin(actor),templateId);
            check(!row.isEmpty(),"模板不存在");
            info=row.get(0);
        }
        return info;
    }
    @PostMapping("/jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    FlowJobService.Job submit(Authentication actor,@RequestParam String code,@RequestParam String plan,
                @RequestParam(defaultValue="未命名模板") String name,@RequestParam(required=false) Long templateId,
                @RequestParam MultiValueMap<String,MultipartFile> files)throws IOException{
        access.requirePublisher(actor,code);
        var config=parse(plan);
        var info=studioTemplate(actor,code,name,templateId);
        var inputs=jobInputs(config,files);
        var template=layout(files,config);
        return jobs.submit(actor,code,info,config,inputs,template==null?null:template.clean(),config.split()==null?"加工结果":"批量导出");
    }
    private List<List<MultipartFile>> jobInputs(Plan config,MultiValueMap<String,MultipartFile> files){
        var inputs=validated(config,files);
        check(!config.outputs().isEmpty(),"请添加输出表");
        for(int i=0;i<inputs.size();i++){
            var src=config.sources().get(i);
            check(src!=null&&src.header()>=1&&src.header()<=100,"表头行须在 1–100 之间");
            check(!inputs.get(i).isEmpty(),"请为「"+src.name()+"」选择工作簿");
        }
        return inputs;
    }
    @PostMapping("/run/{id}/jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    FlowJobService.Job submitRun(Authentication actor,@RequestParam String code,@PathVariable long id,
                    @RequestParam(required=false) String overrides,
                @RequestParam MultiValueMap<String,MultipartFile> files)throws IOException{
        var flow=saved(actor,code,id,files);
        return jobs.submit(actor,code,flow.info(),flow.plan(),jobInputs(flow.plan(),files),flow.layout(),flow.filename(),RuntimeOverrides.parse(json,overrides,flow.plan()));
    }
    @GetMapping("/jobs")
    List<FlowJobService.Job> jobs(Authentication actor){return jobs.list(actor);}
    @GetMapping("/jobs/{id}")
    FlowJobService.Job job(Authentication actor,@PathVariable UUID id){return jobs.get(actor,id.toString());}
    @PostMapping("/jobs/{id}/cancel")
    FlowJobService.Job cancel(Authentication actor,@PathVariable UUID id){return jobs.cancel(actor,id.toString());}
    private ResponseEntity<byte[]> generate(Authentication actor,String code,FlowRunService.Template info,Plan config,
            MultiValueMap<String,MultipartFile> files,Supplier<FlowLayout> layout,String filename,Overrides rules) throws IOException {
        var engine=new FlowEngine(rules);
        var result=process(engine,config,files);
        check(result.error()==null,result.error());
        var template=layout.get();
        List<String> numbers;
        int count=1;
        byte[] bytes;
        if(config.split()!=null){
            var batch=new FlowBatch(engine,config,template,n->numbers(config,n,true));
            numbers=batch.numbers();
            count=batch.size();
            bytes=batch.archive();
            filename+=".zip";
        }else{
            numbers=numbers(config,1,true);
            setSerial(engine,numbers);
            bytes=template==null?engine.export():template.fill(engine,config.bindings());
            filename+=".xlsx";
        }
        var sources=files.entrySet().stream().filter(e->e.getKey().startsWith("source")).flatMap(e->e.getValue().stream())
                .map(MultipartFile::getOriginalFilename).toList();
        int rows=result.outputs().stream().mapToInt(Sample::count).sum();
        runs.archive(actor,code,info,sources,filename,bytes,count,rows,config.activeRule(),numbers);
        if(config.split()==null)return xlsx(bytes,filename);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip")).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
                        .filename(filename,StandardCharsets.UTF_8).build().toString()).body(bytes);
    }
    record Revision(long id,long subject,String name,int revision,String definition,byte[] layout,
                    String visibility,String description,String note,boolean archived){}
    record CloneRequest(String name,String visibility,String description){}
    record RollbackRequest(String changeNote){}

    private Revision visibleRevision(Authentication actor,String code,long id){
        var rows=db.query("""
                SELECT f.* FROM flow_template f JOIN subject s ON f.subject_id=s.id WHERE s.code=? AND f.id=?
                """+VISIBLE,(r,i)->new Revision(id,r.getLong("subject_id"),r.getString("name"),r.getInt("revision"),
                r.getString("definition"),r.getBytes("layout_xlsx"),r.getString("visibility"),r.getString("description"),
                r.getString("change_note"),r.getBoolean("archived")),code,id,access.username(actor),access.isAdmin(actor));
        if(rows.isEmpty())throw new AccessDeniedException("无权访问该模板版本");
        return rows.get(0);
    }
    private long lockSubject(Authentication actor,String code){
        access.requirePublisher(actor,code);
        var ids=db.queryForList("SELECT id FROM subject WHERE code=? FOR UPDATE",Long.class,code);
        check(!ids.isEmpty(),"未找到该主体");
        return ids.get(0);
    }
    private Revision lockFamily(Authentication actor,String code,long id){
        lockSubject(actor,code);
        var target=visibleRevision(actor,code,id);
        // A visible historical revision must not grant control over another author's private revisions.
        var owners=db.queryForList("SELECT created_by FROM flow_template WHERE subject_id=? AND name=? AND visibility='PRIVATE'",
                String.class,target.subject,target.name);
        if(!access.isAdmin(actor)&&owners.stream().anyMatch(owner->!owner.equals(access.username(actor))))
            throw new AccessDeniedException("无权修改该模板的私有版本");
        return target;
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    @PostMapping("/{id}/archive")
    public Object archive(Authentication actor,@RequestParam String code,@PathVariable long id,
                          @RequestParam(defaultValue="true") boolean archived){
        var row=lockFamily(actor,code,id);
        String stamp=archived?"CURRENT_TIMESTAMP":"NULL";
        int count=db.update("UPDATE flow_template SET archived=?,archived_by=?,archived_at="+stamp+" WHERE subject_id=? AND name=?",
                archived,archived?access.username(actor):null,row.subject,row.name);
        return Map.of("name",row.name,"archived",archived,"count",count);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    @DeleteMapping("/{id}")
    public Object delete(Authentication actor,@RequestParam String code,@PathVariable long id){
        var row=lockFamily(actor,code,id);
        // Serialize with archiveFile before checking for a just-committed export.
        db.queryForList("SELECT id FROM flow_template WHERE subject_id=? AND name=? FOR UPDATE",Long.class,row.subject,row.name);
        long count=db.queryForObject("""
                SELECT COUNT(*) FROM flow_run WHERE (subject_code=? AND template_name=?)
                   OR template_id IN (SELECT id FROM flow_template WHERE subject_id=? AND name=?)
                """,Long.class,code,row.name,row.subject,row.name);
        check(count==0,"该模板已有导出运行记录，无法直接删除，建议先归档以保留审计追踪");
        check(db.queryForObject("""
                SELECT COUNT(*) FROM flow_job WHERE subject_code=? AND template_name=? AND status IN ('QUEUED','RUNNING')
                """,Long.class,code,row.name)==0,"该模板有进行中的导出任务，请稍后再试");
        return Map.of("deleted",db.update("DELETE FROM flow_template WHERE subject_id=? AND name=?",row.subject,row.name));
    }
    private int latest(long subject,String name){
        return db.queryForObject("SELECT COALESCE(MAX(revision),0) FROM flow_template WHERE subject_id=? AND name=?",Integer.class,subject,name);
    }
    private Object copy(Authentication actor,Revision source,String name,int revision,String visibility,String description,String note){
        db.update("""
                INSERT INTO flow_template(subject_id,name,revision,definition,layout_xlsx,visibility,description,created_by,change_note,archived)
                VALUES(?,?,?,?,?,?,?,?,?,FALSE)
                """,source.subject,name,revision,source.definition,source.layout,visibility,description,access.username(actor),note);
        long id=db.queryForObject("SELECT id FROM flow_template WHERE subject_id=? AND name=? AND revision=?",Long.class,
                source.subject,name,revision);
        return Map.of("id",id,"name",name,"revision",revision);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    @PostMapping("/{id}/clone")
    public Object cloneTemplate(Authentication actor,@RequestParam String code,@PathVariable long id,@RequestBody CloneRequest body){
        lockSubject(actor,code);
        var source=visibleRevision(actor,code,id);
        String name=Objects.toString(body.name,"").strip();
        String visibility=Objects.toString(body.visibility,source.visibility);
        String description=Objects.toString(body.description,source.description).strip();
        check(!name.isBlank()&&name.length()<=80,"请填写模板名称，最多 80 字");
        check(Set.of("PRIVATE","SHARED").contains(visibility)&&description.length()<=400,"请核对可见范围和说明（最多 400 字）");
        check(latest(source.subject,name)==0,"该名称已被使用，请更换模板名称");
        return copy(actor,source,name,1,visibility,description,"克隆自「"+source.name+"」v"+source.revision);
    }
    @GetMapping("/{id}/diff")
    TemplateDiff diff(Authentication actor,@RequestParam String code,@PathVariable long id,@RequestParam long compareTo){
        requireMember(actor,code);
        var from=visibleRevision(actor,code,compareTo);
        var to=visibleRevision(actor,code,id);
        check(from.subject==to.subject&&from.name.equals(to.name),"请选择同一模板的两个版本");
        return TemplateDiff.compare(from,readPlan(from.definition),to,readPlan(to.definition));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    @PostMapping("/{id}/rollback")
    public Object rollback(Authentication actor,@RequestParam String code,@PathVariable long id,
                           @RequestBody(required=false) RollbackRequest body){
        var source=lockFamily(actor,code,id);
        check(!source.archived,"该模板已归档，请先恢复后再回滚");
        String note=body==null?"":Objects.toString(body.changeNote,"").strip();
        check(note.length()<=500,"变更说明最多 500 字");
        return copy(actor,source,source.name,latest(source.subject,source.name)+1,source.visibility,source.description,
                note.isBlank()?"回滚至 v"+source.revision:note);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    @PostMapping("/save")
    public Object save(Authentication actor,@RequestParam String code,@RequestParam String plan,
                       @RequestParam String name,@RequestParam int base,
                       @RequestParam(defaultValue="SHARED") String visibility,@RequestParam(defaultValue="") String description,
                       @RequestParam(defaultValue="") String changeNote,
                       @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        access.requirePublisher(actor,code);
        description=description.strip();
        changeNote=changeNote.strip();
        check(Set.of("SHARED","PRIVATE").contains(visibility)&&description.length()<=400,"请核对可见范围和说明（最多 400 字）");
        check(changeNote.length()<=500,"变更说明最多 500 字");
        check(base==0 || !changeNote.isBlank(),"方案升版时请填写本次变更说明");
        if(changeNote.isBlank())changeNote="初始版本";
        check(!name.isBlank() && name.length()<=80 && name.equals(name.strip()),"请填写模板名称，最多 80 字，首尾不留空格");
        var engine=new FlowEngine();
        var config=parse(plan);
        var result=process(engine,config,files);
        check(result.error()==null,result.error());
        var template=layout(files,config);
        if(config.split()!=null)new FlowBatch(engine,config,template,n->numbers(config,n,false)).preview(result,0);
        else {
            setSerial(engine,numbers(config,1,false));
            if(template!=null)template.fill(engine,config.bindings());
        }
        long id=lockSubject(actor,code);
        int latest=latest(id,name);
        check(base==latest,"该名称已有更新版本，请重新打开或换名另存");
        if(base>0){
            var previous=db.query("SELECT description,archived FROM flow_template f WHERE subject_id=? AND name=? AND revision=?"+VISIBLE,
                    (r,i)->{
                        check(!r.getBoolean(2),"该模板已归档，请先恢复后再升版");
                        return r.getString(1);
                    },id,name,base,access.username(actor),access.isAdmin(actor));
            if(previous.isEmpty())throw new AccessDeniedException("无权编辑该模板");
            if(description.isBlank())description=previous.get(0);
        }
        db.update("INSERT INTO flow_template(subject_id,name,revision,definition,created_by,layout_xlsx,visibility,description,change_note) VALUES(?,?,?,?,?,?,?,?,?)",
                id,name,base+1,plan,access.username(actor),template==null?null:template.clean(),visibility,description,changeNote);
        return Map.of("revision",base+1);
    }
    @PostMapping(path="/agent",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    void agent(Authentication actor,@RequestParam String code,@RequestBody JsonNode request,
               jakarta.servlet.http.HttpServletResponse response) throws IOException {
        access.requirePublisher(actor,code);
        response.setContentType("text/event-stream;charset=UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL,"no-store");
        response.setHeader("X-Accel-Buffering","no");
        var output=response.getOutputStream();
        assistant.stream(request,chunk->{
            output.write(chunk.getBytes(StandardCharsets.UTF_8));
            output.flush();
        });
    }
    private static ResponseEntity<byte[]> xlsx(byte[] bytes,String file){
        return ResponseEntity.ok().contentType(XLSX).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(file,StandardCharsets.UTF_8).build().toString())
                .body(bytes);
    }
    @GetMapping("/example")
    ResponseEntity<byte[]> example(Authentication actor,@RequestParam String code,@RequestParam String key) throws IOException {
        access.requirePublisher(actor,code);
        if("statement".equals(key))return xlsx(FlowStatementExample.create(),"客户对账单.xlsx");
        if("master".equals(key)){
            try(var file=new org.springframework.core.io.ClassPathResource("templates/master.xlsx").getInputStream()){
                return xlsx(file.readAllBytes(),"master.xlsx");
            }
        }
        if("masterImport".equals(key))return xlsx(FlowMasterExample.contracts(),"导入底稿.xlsx");
        if("masterFbl5n".equals(key))return xlsx(FlowMasterExample.ledger(),"FBL5N客户明细账.xlsx");
        String[][] rows=switch(key) {
            case "orders1" -> new String[][]{{"客户编号","商品","订单金额"},{"C01","显示器","1200"},{"C02","键盘","360"}};
            case "orders2" -> new String[][]{{"客户编号","商品","订单金额"},{"C01","键盘","300"},{"C03","耳机","600"}};
            case "receipts" -> new String[][]{{"客户编号","收款金额"},{"C01","800"},{"C01","400"},{"C02","360"},{"C03","100"}};
            case "clients" -> new String[][]{{"编码","客户名称","区域"},{"C01","示例客户甲","华东"},{"C02","示例客户乙","华北"},{"C03","示例客户丙","华南"}};
            case "contractA" -> new String[][]{{"询证函编号","SAP代码","客户名称","合同号","合同金额","收款合计","应收账款余额","车间发货日期","销区","型号规格"},
                    {"01","C01","示例客户甲","HT100001","1000","200","800","2026-10-08","一区","A"}};
            case "contractB" -> new String[][]{{"询证函编号","SAP代码","客户名称","合同号","合同金额","收款合计","应收账款余额","车间发货日期","销区","型号规格"},
                    {"01","C01","示例客户甲","HT100002","400","100","300","","一区","B"}};
            case "invoice" -> new String[][]{{"客户","合同号","开票金额"},{"C01","HT100001","800"},{"C01","HT100001","200"},{"C01","HT100002","350"}};
            case "ledger" -> new String[][]{{"客户","付款参考","总帐金额","总账科目","凭证日期","凭证类型","凭证编号","反记账","文本"},
                    {"C01","HT100001","800","1122010020","2026-10-08","RV","10001","","合成应收"},
                    {"C01","HT100002","300","1122010020","2026-10-10","RV","10002","","合成应收"}};
            case "stock" -> new String[][]{{"货号","商品","库存","补货线"},{"P01","铅笔","18","20"},{"P02","笔记本","12","10"},{"P03","文件夹","0","15"}};
            default -> throw new IllegalArgumentException("未找到示例");
        };
        try(var book=new XSSFWorkbook();var buffer=new ByteArrayOutputStream()){
            var sheet=book.createSheet("示例");
            for(int i=0;i<rows.length;i++){
                var row=sheet.createRow(i);
                for(int j=0;j<rows[i].length;j++){
                    String value=rows[i][j];
                    if(value.matches("-?[0-9]+"))row.createCell(j).setCellValue(Integer.parseInt(value));
                    else row.createCell(j).setCellValue(value);
                }
            }
            book.write(buffer);
            return xlsx(buffer.toByteArray(),key+".xlsx");
        }
    }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException ex){
        return ResponseEntity.badRequest().body(Map.of("message",Objects.toString(ex.getMessage(),"方案无效")));
    }
}
