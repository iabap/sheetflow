package com.sheetflow;

import com.sheetflow.excel.TabularReader;
import com.sheetflow.excel.FlowEngine;
import com.sheetflow.excel.RuntimeOverrides;
import com.sheetflow.excel.RuntimeOverrides.Overrides;
import com.sheetflow.excel.FlowDataInspector;
import com.sheetflow.excel.TrialAudit;
import com.sheetflow.excel.WorkbookTrace;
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
    private final AuditService audit;
    private static final Set<String> SCOPES=Set.of("SHARED","RESTRICTED","PRIVATE");
    static final String VISIBLE="""
             AND (f.visibility='SHARED' OR COALESCE(NULLIF(f.owner_by,''),f.created_by)=? OR ?=TRUE
               OR (f.visibility='RESTRICTED' AND EXISTS (SELECT 1 FROM flow_template_grant g
                   WHERE g.subject_id=f.subject_id AND g.template_name=f.name AND g.username=? AND g.permission IN ('USE','EDIT'))))
            """;
    private static final String TEMPLATES="""
            SELECT f.id,f.name,f.revision,f.layout_xlsx IS NOT NULL AS has_layout,f.created_by,f.created_at,f.definition,
                   f.archived,f.visibility,f.description,f.change_note,COALESCE(u.display_name,f.created_by) AS creator,
                   COALESCE(NULLIF(f.owner_by,''),f.created_by) AS owner_id,
                   COALESCE(o.display_name,NULLIF(f.owner_by,''),f.created_by) AS owner_name,g.permission
              FROM flow_template f JOIN subject s ON f.subject_id=s.id LEFT JOIN app_user u ON u.username=f.created_by
              LEFT JOIN app_user o ON o.username=COALESCE(NULLIF(f.owner_by,''),f.created_by)
              LEFT JOIN flow_template_grant g ON g.subject_id=f.subject_id AND g.template_name=f.name AND g.username=?
             WHERE s.code=?
            """+VISIBLE;
    private static final MediaType XLSX=MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    FlowController(SecurityConfig.SubjectAccess access, JdbcTemplate db, ObjectMapper mapper, FlowAssistant assistant,SerialService serials,FlowRunService runs,FlowJobService jobs,AuditService audit) {
        this.audit=audit;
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
    private record Rights(String username,boolean admin,boolean publisher){
        boolean manage(java.sql.ResultSet r)throws java.sql.SQLException{
            return publisher&&(admin||username.equals(r.getString("owner_id")));
        }
        boolean edit(java.sql.ResultSet r)throws java.sql.SQLException{
            return manage(r)||(publisher&&"EDIT".equals(r.getString("permission")));
        }
    }
    @GetMapping
    Object list(Authentication actor,@RequestParam String code,@RequestParam(defaultValue="false") boolean includeArchived) {
        access.requirePublisher(actor,code);
        var rights=new Rights(access.username(actor),access.isAdmin(actor),true);
        return db.query(TEMPLATES+(includeArchived&&rights.publisher?"":" AND f.archived=FALSE")+" ORDER BY f.id DESC",(r,i)->Map.ofEntries(
                Map.entry("ownerBy",r.getString("owner_id")),Map.entry("ownerName",r.getString("owner_name")),
                Map.entry("canEdit",rights.edit(r)),Map.entry("canManage",rights.manage(r)),
                Map.entry("archived",r.getBoolean("archived")),Map.entry("name",r.getString("name")),Map.entry("revision",r.getInt("revision")),Map.entry("definition",r.getString("definition")),
                Map.entry("id",r.getLong("id")),Map.entry("hasLayout",r.getBoolean("has_layout")),Map.entry("createdBy",r.getString("created_by")),
                Map.entry("createdByName",r.getString("creator")),Map.entry("createdAt",r.getTimestamp("created_at").toInstant()),
                Map.entry("visibility",r.getString("visibility")),Map.entry("description",r.getString("description")),
                Map.entry("changeNote",r.getString("change_note"))),
                rights.username,code,rights.username,rights.admin,rights.username);
    }
    private void requireMember(Authentication actor,String code) {
        if(!access.canSeeProfile(actor,code))throw new AccessDeniedException("无该主体模板使用权限");
    }
    record RunnableFlow(long id,String name,int revision,boolean hasLayout,String createdBy,java.time.Instant createdAt,
                        String instructions,List<Source> sources,int stepCount,int outputCount,int bindingCount,
                        boolean split,String splitField,String createdByName,String visibility,String description,String changeNote,String serialRule,boolean archived,
                        String ownerBy,String ownerName,boolean canEdit,boolean canManage) {}
    @GetMapping("/runnable")
    List<RunnableFlow> runnable(Authentication actor,@RequestParam String code,@RequestParam(defaultValue="false") boolean includeArchived) {
        requireMember(actor,code);
        var rights=new Rights(access.username(actor),access.isAdmin(actor),access.canPublish(actor,code));
        return db.query(TEMPLATES+(includeArchived&&rights.publisher?"":" AND f.archived=FALSE")+" ORDER BY f.name ASC,f.revision DESC",(r,i)->{
            var plan=readPlan(r.getString("definition"));
            return new RunnableFlow(r.getLong("id"),r.getString("name"),r.getInt("revision"),r.getBoolean("has_layout"),
                    r.getString("created_by"),r.getTimestamp("created_at").toInstant(),Objects.toString(plan.instructions(),""),
                    plan.sources(),plan.steps().size(),plan.outputs().size(),plan.bindings()==null?0:plan.bindings().size(),
                    plan.split()!=null,plan.split()==null?"":plan.split().field(),r.getString("creator"),r.getString("visibility"),r.getString("description"),r.getString("change_note"),plan.activeRule(),r.getBoolean("archived"),
                    r.getString("owner_id"),r.getString("owner_name"),rights.edit(r),rights.manage(r));
        },rights.username,code,rights.username,rights.admin,rights.username);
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
        },code,id,access.username(actor),access.isAdmin(actor),access.username(actor));
        check(found.size()==1,"未找到已保存的模板版本");
        return found.get(0);
    }
    @PostMapping("/run/{id}/trial")
    Object runTrial(Authentication actor,@RequestParam String code,@PathVariable long id,
                    @RequestParam(required=false) String overrides,
                    @RequestParam(defaultValue="0") int previewIndex,
                    @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        files=resolve(actor,code,files);
        var flow=saved(actor,code,id,files);
        var engine=new FlowEngine(RuntimeOverrides.parse(json,overrides,flow.plan()));
        return preview(engine,flow.plan(),uploads(flow.plan(),files),previewIndex,flow::template).audited(engine,flow.plan());
    }
    @PostMapping("/run/{id}/diagnose")
    Object diagnose(Authentication actor,@RequestParam String code,@PathVariable long id,
                    @RequestParam(required=false) String overrides,
                    @RequestParam(required=false) Long modelId,
                    @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        files=resolve(actor,code,files);
        var flow=saved(actor,code,id,files);
        return assistant.diagnose(inspectRun(flow,files,overrides,false),modelId,access.actorId(actor));
    }
    private FlowDataInspector.Inspection inspectRun(SavedFlow flow,MultiValueMap<String,MultipartFile> files,
                                                    String overrides,boolean full)throws IOException{
        var rules=RuntimeOverrides.parse(json,overrides,flow.plan());
        var inputs=uploads(flow.plan(),files);
        var engine=FlowEngine.forInspection(rules);
        var result=preview(engine,flow.plan(),inputs,0,flow::template).result();
        return full?FlowDataInspector.inspectFull(flow.plan(),flow.layout()!=null,inputs,engine,result,rules)
                :FlowDataInspector.inspect(flow.plan(),flow.layout()!=null,inputs,engine,result,rules);
    }
    @PostMapping("/run/{id}/diagnose/export")
    void exportDiagnosis(Authentication actor,@RequestParam String code,@PathVariable long id,
                         @RequestParam(required=false) String overrides,
                         @RequestParam MultiValueMap<String,MultipartFile> files,
                         jakarta.servlet.http.HttpServletResponse response)throws IOException{
        files=resolve(actor,code,files);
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
        files=resolve(actor,code,files);
        var flow=saved(actor,code,id,files);
        return generate(actor,code,flow.info(),flow.plan(),files,flow::template,flow.filename(),RuntimeOverrides.parse(json,overrides,flow.plan()));
    }
    @GetMapping("/run/{id}/layout")
    ResponseEntity<byte[]> runLayout(Authentication actor,@RequestParam String code,@PathVariable long id) {
        requireMember(actor,code);
        return reference(actor,code,id);
    }
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private FlowFileStore fileStore;
    @org.springframework.beans.factory.annotation.Autowired
    private FlowDraftService drafts;

    record SummaryRequest(String code,String plan,Long modelId,List<String> layoutSheets){}
    @PostMapping("/summarize")
    FlowAssistant.Summary summarize(Authentication actor,@RequestBody SummaryRequest req){
        access.requirePublisher(actor,req.code());
        check(req.plan()!=null,"请选择模板方案");
        var parsed=parse(req.plan());
        check(parsed!=null&&parsed.sources()!=null&&parsed.steps()!=null&&parsed.outputs()!=null,"模板方案不完整");
        check(req.layoutSheets()==null||req.layoutSheets().size()<=256&&req.layoutSheets().stream().allMatch(s->s!=null&&s.length()<=80),"版式工作表无效");
        return assistant.summarize(parsed,req.layoutSheets(),req.modelId(),access.actorId(actor));
    }

    @PostMapping("/uploads")
    Object upload(Authentication actor,@RequestParam String code,@RequestParam String kind,
                  @RequestParam MultipartFile file)throws IOException{
        requireMember(actor,code);
        if(!"source".equals(kind))access.requirePublisher(actor,code);
        return Map.of("id",fileStore.store(access.username(actor),code,kind,file));
    }
    @ExceptionHandler(FlowFileStore.Expired.class)
    ResponseEntity<?> expired(FlowFileStore.Expired expired){
        return ResponseEntity.status(HttpStatus.GONE).body(Map.of("code","UPLOAD_EXPIRED","missing",expired.missing,"message","临时文件已过期，请重新选择文件"));
    }
    private MultiValueMap<String,MultipartFile> resolve(Authentication actor,String code,MultiValueMap<String,MultipartFile> files)throws IOException{
        return fileStore==null?files:fileStore.resolve(access.username(actor),code,files,sourceId->drafts.lookup(actor,code,sourceId));
    }
    @PostMapping(value="/inspect",params="uploadIds")
    Object inspectStored(Authentication actor,@RequestParam String code,
                         @RequestParam(required=false) Integer sheetIndex,@RequestParam(required=false) Integer header)throws IOException{
        var files=resolve(actor,code,new org.springframework.util.LinkedMultiValueMap<>());
        check(files.size()==1&&files.containsKey("file")&&files.get("file").size()==1,"请选择一份源文件");
        return inspect(actor,code,files.getFirst("file"),sheetIndex,header);
    }
    @PostMapping(value="/layout",params="uploadIds")
    Object layoutStored(Authentication actor,@RequestParam String code)throws IOException{
        var files=resolve(actor,code,new org.springframework.util.LinkedMultiValueMap<>());
        check(files.size()==1&&files.containsKey("layout")&&files.get("layout").size()==1,"请选择一份版式");
        return inspectLayout(actor,code,files.getFirst("layout"));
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
        String active=access.canPublish(actor,code)?"":" AND f.archived=FALSE";
        var layouts=db.query("SELECT f.layout_xlsx FROM flow_template f JOIN subject s ON f.subject_id=s.id WHERE s.code=? AND f.id=? AND f.layout_xlsx IS NOT NULL"+active+VISIBLE,
                (r,i)->r.getBytes(1),code,id,access.username(actor),access.isAdmin(actor),access.username(actor));
        check(layouts.size()==1,"未找到已保存的 Excel 模板");
        return xlsx(layouts.get(0),"已保存版式.xlsx");
    }
    private static void validateLayout(MultipartFile file){
        String name=file.getOriginalFilename();
        check(name!=null&&name.toLowerCase(Locale.ROOT).endsWith(".xlsx")&&!file.isEmpty()&&file.getSize()<=5L*1024*1024,
                "请选择不超过 5 MB 的非空 .xlsx 版式");
    }
    static FlowLayout layout(MultiValueMap<String,MultipartFile> files,Plan plan) {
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
    static List<List<Upload>> uploads(Plan plan,MultiValueMap<String,MultipartFile> files) throws IOException {
        var inputs=new ArrayList<List<Upload>>();
        for(var group:validated(plan,files)){
            var data=new ArrayList<Upload>();
            for(var file:group)data.add(new Upload(file.getOriginalFilename(),file.getBytes(),FlowFileStore.parsed(file)));
            inputs.add(data);
        }
        return inputs;
    }
    private static List<List<MultipartFile>> validated(Plan plan,MultiValueMap<String,MultipartFile> files){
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
        var engine=new FlowEngine();
        var resolved=resolve(actor,code,files);
        return preview(engine,config,uploads(config,resolved),previewIndex,()->layout(resolved,config))
                .forDesigner(engine,config).audited(engine,config);
    }
    // The amount evidence belongs only in the authenticated trial response. Neither
    // the diagnostic summary nor an assistant request receives this wrapper.
    private record TrialView(TrialResult result,FlowBatch batch,boolean layout) {
        TrialView(TrialResult result){this(result,null,false);}
        TrialView forDesigner(FlowEngine engine,Plan plan){
            return new TrialView(WorkbookTrace.attach(engine,plan,result,batch,layout),batch,layout);
        }
        Object audited(FlowEngine engine,Plan plan){
            return new TrialAudit.Response(result,TrialAudit.inspect(plan,engine,result,batch,layout));
        }
    }
    private TrialView preview(FlowEngine engine,Plan config,List<List<Upload>> inputs,int previewIndex,Supplier<FlowLayout> layout) {
        var result=engine.run(config,inputs);
        if(result.error()!=null)return new TrialView(result);
        try {
            var template=layout.get();
            if(config.split()!=null){
                var batch=new FlowBatch(engine,config,template,n->numbers(config,n,false));
                return new TrialView(batch.preview(result,previewIndex),batch,template!=null);
            }
            setSerial(engine,numbers(config,1,false));
            if(template==null)return new TrialView(new Preview(result.stages(),result.outputs(),null,engine.outputView()));
            if(config.bindings()==null || config.bindings().isEmpty())return new TrialView(result,null,true);
            return new TrialView(new Preview(result.stages(),result.outputs(),null,template.preview(engine,config.bindings())),null,true);
        } catch (IllegalArgumentException e){
            return new TrialView(new Preview(result.stages(),result.outputs(),e.getMessage(),null));
        } catch (IOException | RuntimeException e){
            return new TrialView(new Preview(result.stages(),result.outputs(),"模板填充失败，请检查标注、公式和合并区域",null));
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
        var resolved=resolve(actor,code,files);
        return generate(actor,code,info,config,resolved,()->layout(resolved,config),config.split()==null?"加工结果":"批量导出",Overrides.EMPTY);
    }
    private FlowRunService.Template studioTemplate(Authentication actor,String code,String name,Long templateId){
        check(name.length()<=80,"模板名过长");
        var info=new FlowRunService.Template(null,name,0,"STUDIO");
        if(templateId!=null){
            var row=db.query(TEMPLATES+" AND f.archived=FALSE AND f.id=?",(r,i)->new FlowRunService.Template(templateId,r.getString("name"),
                    r.getInt("revision"),"STUDIO"),access.username(actor),code,access.username(actor),access.isAdmin(actor),access.username(actor),templateId);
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
        files=resolve(actor,code,files);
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
        files=resolve(actor,code,files);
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
                    String visibility,String description,String note,boolean archived,String owner){}
    record CloneRequest(String name,String visibility,String description){}
    record RollbackRequest(String changeNote){}

    private Revision visibleRevision(Authentication actor,String code,long id){
        String active=access.canPublish(actor,code)?"":" AND f.archived=FALSE";
        var rows=db.query("""
                SELECT f.*,COALESCE(NULLIF(f.owner_by,''),f.created_by) AS owner_id FROM flow_template f JOIN subject s ON f.subject_id=s.id WHERE s.code=? AND f.id=?
                """+active+VISIBLE,(r,i)->new Revision(id,r.getLong("subject_id"),r.getString("name"),r.getInt("revision"),
                r.getString("definition"),r.getBytes("layout_xlsx"),r.getString("visibility"),r.getString("description"),
                r.getString("change_note"),r.getBoolean("archived"),r.getString("owner_id")),code,id,access.username(actor),access.isAdmin(actor),access.username(actor));
        if(rows.isEmpty())throw new AccessDeniedException("无权访问该模板版本");
        return rows.get(0);
    }
    private long lockSubject(Authentication actor,String code){
        access.requirePublisher(actor,code);
        var ids=db.queryForList("SELECT id FROM subject WHERE code=? FOR UPDATE",Long.class,code);
        check(!ids.isEmpty(),"未找到该主体");
        return ids.get(0);
    }
    private boolean manages(Authentication actor,Revision row){
        return access.isAdmin(actor)||access.username(actor).equals(row.owner);
    }
    private Revision lockFamily(Authentication actor,String code,long id){
        lockSubject(actor,code);
        var row=visibleRevision(actor,code,id);
        if(!manages(actor,row))throw new AccessDeniedException("仅所有者和管理员可管理模板");
        return row;
    }
    private Revision editable(Authentication actor,String code,long id){
        var row=visibleRevision(actor,code,id);
        if(!manages(actor,row)&&db.queryForObject("""
                SELECT COUNT(*) FROM flow_template_grant WHERE subject_id=? AND template_name=? AND username=? AND permission='EDIT'
                """,Integer.class,row.subject,row.name,access.username(actor))==0)
            throw new AccessDeniedException("无权编辑该模板");
        return row;
    }
    record Candidate(String username,String displayName,String role){}
    record Grant(String username,String permission){}
    record GrantEdit(String visibility,List<Grant> grants){}
    private List<Candidate> candidates(Revision row){
        return db.query("""
                SELECT u.username,u.display_name,u.role FROM app_user u WHERE u.enabled=TRUE AND u.username<>?
                AND (u.role='ADMIN' OR u.all_subjects=TRUE OR EXISTS (
                    SELECT 1 FROM app_user_subject a WHERE a.user_id=u.id AND a.subject_id=?))
                ORDER BY u.username
                """,(r,i)->new Candidate(r.getString(1),r.getString(2),r.getString(3)),row.owner,row.subject);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    @GetMapping("/{id}/grants")
    public Object grants(Authentication actor,@RequestParam String code,@PathVariable long id){
        var row=lockFamily(actor,code,id);
        var grants=db.query("""
                SELECT g.username,u.display_name,u.role,g.permission FROM flow_template_grant g
                JOIN app_user u ON g.username=u.username WHERE g.subject_id=? AND g.template_name=? ORDER BY g.username
                """,(r,i)->Map.of("username",r.getString(1),"displayName",r.getString(2),"role",r.getString(3),
                        "permission",r.getString(4)),row.subject,row.name);
        String ownerName=db.queryForList("SELECT display_name FROM app_user WHERE username=?",String.class,row.owner)
                .stream().findFirst().orElse(row.owner);
        return Map.of("templateName",row.name,"visibility",row.visibility,"ownerBy",row.owner,"ownerName",ownerName,
                "grants",grants,"candidates",candidates(row));
    }
    private void clearGrants(Revision row){
        db.update("DELETE FROM flow_template_grant WHERE subject_id=? AND template_name=?",row.subject,row.name);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    @PutMapping("/{id}/grants")
    public Object saveGrants(Authentication actor,@RequestParam String code,@PathVariable long id,@RequestBody GrantEdit body){
        var row=lockFamily(actor,code,id);
        check(body.visibility!=null&&SCOPES.contains(body.visibility)&&body.grants!=null,"请核对可见范围和授权列表");
        var eligible=new HashMap<String,String>();
        for(var user:candidates(row))eligible.put(user.username,user.role);
        clearGrants(row);
        for(var grant:body.grants){
            check(grant!=null&&("USE".equals(grant.permission)||"EDIT".equals(grant.permission)),"授权类型无效");
            String role=eligible.remove(grant.username);
            check(role!=null,"授权用户不可用、无主体权限或重复");
            check(!"OPERATOR".equals(role)||!"EDIT".equals(grant.permission),"操作员仅可使用模板");
            db.update("""
                    INSERT INTO flow_template_grant(subject_id,template_name,username,permission,granted_by)
                    VALUES(?,?,?,?,?)
                    """,row.subject,row.name,grant.username,grant.permission,access.username(actor));
        }
        db.update("UPDATE flow_template SET visibility=? WHERE subject_id=? AND name=?",body.visibility,row.subject,row.name);
        audit.record(actor,code,"TEMPLATE_GRANT_UPDATE",row.name,body.visibility+" members="+body.grants.size());
        return Map.of("ok",true);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    @PostMapping("/{id}/archive")
    public Object archive(Authentication actor,@RequestParam String code,@PathVariable long id,
                          @RequestParam(defaultValue="true") boolean archived){
        var row=lockFamily(actor,code,id);
        if(!archived)validateRule(readPlan(latestRevision(row).definition));
        audit.record(actor,code,archived?"TEMPLATE_ARCHIVE":"TEMPLATE_RESTORE",row.name,"");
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
        clearGrants(row);
        audit.record(actor,code,"TEMPLATE_DELETE",row.name,"");
        return Map.of("deleted",db.update("DELETE FROM flow_template WHERE subject_id=? AND name=?",row.subject,row.name));
    }
    private int latest(long subject,String name){
        return db.queryForObject("SELECT COALESCE(MAX(revision),0) FROM flow_template WHERE subject_id=? AND name=?",Integer.class,subject,name);
    }
    private record Head(String visibility,String definition){}
    private Head latestRevision(Revision row){
        return db.queryForObject("SELECT visibility,definition FROM flow_template WHERE subject_id=? AND name=? ORDER BY revision DESC LIMIT 1",
                (r,i)->new Head(r.getString(1),r.getString(2)),row.subject,row.name);
    }
    private void validateRule(Plan plan){
        if(plan.activeRule()!=null)check(db.queryForObject("SELECT COUNT(*) FROM serial_rule WHERE code=?",Integer.class,plan.activeRule())==1,
                "流水号规则不存在，请重新选择");
    }
    private Object copy(Authentication actor,String code,Revision source,String name,int revision,String visibility,String description,String note){
        validateRule(readPlan(source.definition));
        audit.record(actor,code,revision==1?"TEMPLATE_CLONE":"TEMPLATE_ROLLBACK",name,"source="+source.id+" v"+revision);
        db.update("""
                INSERT INTO flow_template(subject_id,name,revision,definition,layout_xlsx,visibility,description,created_by,change_note,archived,owner_by)
                VALUES(?,?,?,?,?,?,?,?,?,FALSE,?)
                """,source.subject,name,revision,source.definition,source.layout,visibility,description,access.username(actor),note,revision==1?access.username(actor):source.owner);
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
        check(SCOPES.contains(visibility)&&description.length()<=400,"请核对可见范围和说明（最多 400 字）");
        check(latest(source.subject,name)==0,"该名称已被使用，请更换模板名称");
        return copy(actor,code,source,name,1,visibility,description,"克隆自「"+source.name+"」v"+source.revision);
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
        lockSubject(actor,code);
        var source=editable(actor,code,id);
        check(!source.archived,"该模板已归档，请先恢复后再回滚");
        String note=body==null?"":Objects.toString(body.changeNote,"").strip();
        check(note.length()<=500,"变更说明最多 500 字");
        return copy(actor,code,source,source.name,latest(source.subject,source.name)+1,latestRevision(source).visibility,source.description,
                note.isBlank()?"回滚至 v"+source.revision:note);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    @PostMapping("/save")
    public Object save(Authentication actor,@RequestParam String code,@RequestParam String plan,
                       @RequestParam String name,@RequestParam int base,
                       @RequestParam(defaultValue="SHARED") String visibility,@RequestParam(defaultValue="") String description,
                       @RequestParam(defaultValue="") String changeNote,@RequestParam(required=false) String draftId,
                       @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        access.requirePublisher(actor,code);
        if(draftId!=null&&!draftId.isBlank())FlowDraftService.uuid(draftId);
        description=description.strip();
        changeNote=changeNote.strip();
        check(SCOPES.contains(visibility)&&description.length()<=400,"请核对可见范围和说明（最多 400 字）");
        check(changeNote.length()<=500,"变更说明最多 500 字");
        check(base==0 || !changeNote.isBlank(),"方案升版时请填写本次变更说明");
        if(changeNote.isBlank())changeNote="初始版本";
        check(!name.isBlank() && name.length()<=80 && name.equals(name.strip()),"请填写模板名称，最多 80 字，首尾不留空格");
        var engine=new FlowEngine();
        var config=parse(plan);
        files=resolve(actor,code,files);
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
        validateRule(config);
        String owner=access.username(actor);
        if(base>0){
            long previousId=db.queryForObject("SELECT id FROM flow_template WHERE subject_id=? AND name=? AND revision=?",Long.class,id,name,base);
            var previous=editable(actor,code,previousId);
            check(!previous.archived,"该模板已归档，请先恢复后再升版");
            owner=previous.owner;
            if(!visibility.equals(previous.visibility)){
                if(!manages(actor,previous))throw new AccessDeniedException("协作者不能修改可见范围");
                db.update("UPDATE flow_template SET visibility=? WHERE subject_id=? AND name=?",visibility,id,name);
            }
            if(description.isBlank())description=previous.description;
        }
        audit.record(actor,code,"TEMPLATE_SAVE",name,"v"+(base+1)+" "+visibility);
        db.update("INSERT INTO flow_template(subject_id,name,revision,definition,created_by,layout_xlsx,visibility,description,change_note,owner_by) VALUES(?,?,?,?,?,?,?,?,?,?)",
                id,name,base+1,plan,access.username(actor),template==null?null:template.clean(),visibility,description,changeNote,owner);
        if(draftId!=null&&!draftId.isBlank())drafts.delete(actor,code,draftId);
        return Map.of("revision",base+1);
    }
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<AgentWorkspaceService> workspaces;

    @PostMapping("/agent/workspace")
    Object workspace(Authentication actor,@RequestParam String code,@RequestParam String plan,
                     @RequestParam MultiValueMap<String,MultipartFile> files)throws IOException{
        access.requirePublisher(actor,code);
        var config=parse(plan);
        files=resolve(actor,code,files);
        var ref=files.getFirst("reference");
        check(files.getOrDefault("reference",List.of()).size()<=1,"仅支持一份参考文件");
        var parts=new org.springframework.util.LinkedMultiValueMap<>(files);
        parts.remove("reference");
        var inputs=uploads(config,parts);
        var layout=parts.getFirst("layout");
        check(parts.getOrDefault("layout",List.of()).size()<=1,"仅支持一份版式");
        if(layout!=null)validateLayout(layout);
        try{
            var w=workspaces.getObject().create(actor,code,config,inputs,layout==null?null:layout.getBytes(),
                    ref==null?null:ref.getOriginalFilename(),ref==null?null:ref.getBytes());
            return Map.of("workspaceId",w.id(),"sourceCount",inputs.stream().mapToInt(List::size).sum(),
                    "hasLayout",layout!=null,"hasReference",ref!=null,"referenceFiles",w.referenceFiles());
        }catch(IOException|IllegalArgumentException e){throw new IllegalArgumentException("请检查模板或参考成品的格式、大小和压缩包内容");}
    }
    @DeleteMapping("/agent/workspace/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeWorkspace(Authentication actor,@PathVariable String id)throws IOException{workspaces.getObject().remove(actor,id);}

    @PostMapping(path="/agent",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    void agent(Authentication actor,@RequestParam String code,@RequestBody JsonNode request,
               jakarta.servlet.http.HttpServletResponse response) throws IOException {
        access.requirePublisher(actor,code);
        String workspaceId=request.at("/state/workspaceId").asText("");
        var workspace=workspaceId.isBlank()?null:workspaces.getObject().get(actor,code,workspaceId);
        response.setContentType("text/event-stream;charset=UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL,"no-store");
        response.setHeader("X-Accel-Buffering","no");
        var output=response.getOutputStream();
        assistant.stream(request,workspace,access.actorId(actor),chunk->{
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
