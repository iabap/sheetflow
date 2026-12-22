package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.*;
import org.springframework.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import static com.sheetflow.McpProtocol.check;

@RestController
@RequestMapping("/api/mcp")
class McpController {
    private final SecurityConfig.SubjectAccess access;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final FlowDraftService drafts;
    private final SerialService serials;
    private final AuditService audit;
    private final McpWorkCache cache;
    private McpWorkCache.Owner owner(Authentication actor,String code){
        return new McpWorkCache.Owner(access.actorId(actor),code);
    }
    String rememberDraft(Authentication actor,String code,JsonNode plan){
        var text=plan.toString();
        if(text.getBytes(StandardCharsets.UTF_8).length>McpProtocol.MAX_PLAN)return "";
        return cache.remember(owner(actor,code),text);
    }
    String resolve(Authentication actor,String code,String raw)throws IOException{
        access.requirePublisher(actor,code);
        return cache.resolve(owner(actor,code),raw,json);
    }

    McpController(SecurityConfig.SubjectAccess access,JdbcTemplate db,ObjectMapper mapper,FlowDraftService drafts,
                  SerialService serials,AuditService audit,McpWorkCache cache){
        this.cache=cache;
        this.access=access;this.db=db;this.drafts=drafts;this.serials=serials;this.audit=audit;
        json=mapper.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        // Studio edits the original JSON. Reject values that Jackson would silently convert for a trial.
        for(var type:List.of(LogicalType.Integer,LogicalType.Boolean))
            json.coercionConfigFor(type).setCoercion(CoercionInputShape.String,CoercionAction.Fail);
        json.coercionConfigFor(LogicalType.Boolean).setCoercion(CoercionInputShape.Integer,CoercionAction.Fail);
        for(var shape:List.of(CoercionInputShape.Float,CoercionInputShape.Integer,CoercionInputShape.Boolean))
            json.coercionConfigFor(LogicalType.Textual).setCoercion(shape,CoercionAction.Fail);
    }
    record Subject(String code,String name){}
    record Rule(String code,String name,String preview){}
    @GetMapping("/schema")
    Object schema(Authentication actor){
        var groups=access.groups(actor);
        var subjects=db.query("""
                SELECT s.code,COALESCE((SELECT p.subject_name FROM profile_version p WHERE p.subject_id=s.id
                    ORDER BY version_no DESC LIMIT 1),s.code) FROM subject s ORDER BY s.code
                """,(r,i)->new Subject(r.getString(1),r.getString(2))).stream()
                .filter(s->groups.contains("sheetflow:"+s.code+":publisher")||groups.contains("xzf:"+s.code+":publisher")).toList();
        if(subjects.isEmpty())throw new AccessDeniedException("没有可发布的主体");
        var result=McpProtocol.schema();
        result.put("subjects",subjects);
        result.put("serialRules",db.query("SELECT * FROM serial_rule ORDER BY code",SerialService.READ).stream()
                .map(r->new Rule(r.code(),r.name(),SerialService.summary(r,LocalDate.now()).nextPreview())).toList());
        return result;
    }
    @PostMapping("/inspect-source")
    Object inspect(Authentication actor,@RequestParam String code,@RequestParam MultipartFile file,
                   @RequestParam(required=false) Integer sheetIndex,@RequestParam(required=false) Integer header,
                   @RequestParam(defaultValue="false") boolean includeGrid,@RequestParam(defaultValue="1") int startRow,
                   @RequestParam(defaultValue="15") int rowCount){
        access.requirePublisher(actor,code);
        TabularReader.validate(file.getOriginalFilename(),file.getSize());
        check(startRow>=1&&startRow<=50&&rowCount>=1&&rowCount<=25,"查看范围须从第 1–50 行开始，读取 1–25 行");
        try{
            var upload=new Upload(file.getOriginalFilename(),file.getBytes());
            var sheets=FlowEngine.inspect(upload,sheetIndex,header);
            if(!includeGrid)return Map.of("sheets",sheets);
            check(!sheets.isEmpty(),"未找到工作表");
            var first=sheets.get(0);
            var src=new Source("数据源",first.sheet(),first.header());
            return Map.of("sheets",sheets,"grid",TabularReader.grid(upload,src,startRow,rowCount,true,s->s));
        }catch(IOException e){throw new IllegalArgumentException("无法读取数据文件，请检查文件格式和工作表");}
    }
    @PostMapping("/inspect-layout")
    Object layout(Authentication actor,@RequestParam String code,@RequestParam MultipartFile layout){
        access.requirePublisher(actor,code);
        FlowFileStore.validate("layout",layout);
        try{return FlowLayout.inspect(layout.getBytes());}
        catch(IOException|RuntimeException e){throw new IllegalArgumentException("无法读取版式，请使用普通 .xlsx 文件");}
    }
    @PostMapping("/analyze-regions")
    Object regions(Authentication actor,@RequestParam String code,@RequestParam MultipartFile layout)throws IOException{
        access.requirePublisher(actor,code);
        FlowFileStore.validate("layout",layout);
        return RenderReview.analyze(new FlowLayout(layout.getBytes()).clean());
    }

    @PostMapping("/review")
    Object review(Authentication actor,@RequestParam String code,@RequestParam String plan,@RequestParam String action,
                  @RequestParam(defaultValue="0") int previewIndex,@RequestParam MultiValueMap<String,MultipartFile> files)throws IOException{
        access.requirePublisher(actor,code);
        check(previewIndex>=0,"预览文件序号不能为负数");
        var config=parse(resolve(actor,code,plan)).plan();
        var engine=new FlowEngine();
        var inputs=new LinkedMultiValueMap<String,MultipartFile>(files);
        inputs.remove("reference");
        var result=cache.run(owner(actor,code),engine,config,FlowController.uploads(config,inputs));
        check(result.error()==null,result.error());
        var template=FlowController.layout(files,config);
        byte[] bytes;
        if(config.split()!=null){
            var batch=new FlowBatch(engine,config,template,n->config.activeRule()==null?List.of():serials.preview(config.activeRule(),n));
            check(previewIndex<batch.size(),"请选择有效的分文件序号");
            bytes=batch.workbook(previewIndex);
        }else{
            check(previewIndex==0,"单文件预览序号必须为 0");
            if(config.activeRule()!=null)engine.serial(serials.preview(config.activeRule(),1).get(0));
            bytes=template==null?engine.export():template.fill(engine,config.bindings());
        }
        return switch(action){
            case "render_preview" -> RenderReview.preview(bytes);
            case "validate_formulas" -> RenderReview.analyze(bytes);
            case "compare_reference" -> {
                var ref=files.getFirst("reference");
                check(ref!=null&&ref.getSize()<=20L*1024*1024&&Objects.toString(ref.getOriginalFilename(),"").toLowerCase(Locale.ROOT).endsWith(".xlsx"),
                        "请选择对应的单份历史成品 xlsx（最多 20 MB）");
                yield RenderReview.compare(bytes,ref.getBytes());
            }
            case "export_sample" -> {
                check(bytes.length<=2*1024*1024,"样本超过 2 MiB，请在网页导出");
                yield Map.of("filename","sample.xlsx","base64",Base64.getEncoder().encodeToString(bytes),"previewOnly",true);
            }
            default -> throw new IllegalArgumentException("未知的成品检查方式");
        };
    }

    private McpProtocol.Parsed parse(String text){
        var parsed=McpProtocol.parse(json,text);
        var plan=parsed.plan();
        for(String rule:new String[]{plan.serialRule(),plan.split()==null?null:plan.split().serialRule()})
            if(rule!=null&&!rule.isBlank())check(db.queryForObject("SELECT COUNT(*) FROM serial_rule WHERE code=?",Integer.class,rule)==1,
                    "流水号规则不存在，请重新选择");
        return parsed;
    }
    record Stage(String name,int count,List<String> fields,List<Line> sampleRows,List<String> notes,Map<String,List<String>> enums){}
    record ResultSheet(String sheet,int count,List<String> fields,List<Line> sampleRows){}
    record Trial(boolean ok,String error,List<Stage> stages,List<ResultSheet> outputs,WorkbookView workbook,
                 List<FlowBatch.FileInfo> files,TrialAudit.Report audit){}
    private Trial trial(McpWorkCache.Owner owner,Plan plan,MultiValueMap<String,MultipartFile> parts,int index,
                        boolean show,boolean validate,MultipartFile reference,Map<String,Object> extra)throws IOException{
        var uploads=FlowController.uploads(plan,parts);
        if(parts.containsKey("layout")){
            check(parts.get("layout").size()==1,"请选择一份版式");
            FlowFileStore.validate("layout",parts.getFirst("layout"));
        }
        var engine=new FlowEngine();
        var full=cache.run(owner,engine,plan,uploads);
        extra.put("reusedSources",engine.reusedSources());
        extra.put("reusedSteps",engine.reusedSteps());
        TrialResult result=full;
        FlowBatch batch=null;
        boolean layout=parts.containsKey("layout");
        if(full.error()==null){
            try{
                var template=FlowController.layout(parts,plan);
                if(plan.split()!=null){
                    batch=new FlowBatch(engine,plan,template,n->plan.activeRule()==null?List.of():serials.preview(plan.activeRule(),n));
                    check(index<batch.size(),"请选择有效的预览文件");
                }else if(plan.activeRule()!=null)engine.serial(serials.preview(plan.activeRule(),1).get(0));
                WorkbookView view=null;
                if(validate||reference!=null){
                    var bytes=batch!=null?batch.workbook(index):template==null?engine.export():template.fill(engine,plan.bindings());
                    extra.put("formulas",RenderReview.analyze(bytes));
                    if(reference!=null)extra.put("comparison",RenderReview.compare(bytes,reference.getBytes()));
                    if(show)view=RenderReview.preview(bytes);
                }else if(batch!=null){
                    if(show)result=batch.preview(full,index);
                    else if(layout)batch.workbook(index);
                }else if(template!=null){
                    if(show)view=template.preview(engine,plan.bindings());
                    else template.fill(engine,plan.bindings());
                }else if(show)view=engine.outputView();
                if(batch==null)result=new Preview(full.stages(),full.outputs(),null,view);
                else if(result==full)result=batch.withView(full,index,view);
            }catch(IllegalArgumentException e){
                result=new Preview(full.stages(),full.outputs(),Objects.toString(e.getMessage(),"请检查版式和分组"),null);
            }catch(IOException|RuntimeException e){
                result=new Preview(full.stages(),full.outputs(),"模板填充失败，请检查标注、公式和合并区域",null);
            }
        }
        var split=result instanceof FlowBatch.Trial t?t:null;
        var outputs=split==null?full.outputs():split.outputs();
        return new Trial(result.error()==null,result.error(),
                result.stages().stream().map(s->new Stage(s.name(),s.count(),s.fields(),s.rows().stream().limit(5).toList(),s.notes(),s.enums())).toList(),
                outputs.stream().map(s->new ResultSheet(s.name(),s.count(),s.fields(),s.rows().stream().limit(5).toList())).toList(),
                split==null?((Preview)result).workbook():split.workbook(),split==null?List.of():split.files(),
                TrialAudit.inspect(plan,engine,result,batch,layout));
    }
    @PostMapping("/dry-run")
    Object dryRun(Authentication actor,@RequestParam String code,@RequestParam String plan,
                  @RequestParam(defaultValue="0") int previewIndex,@RequestParam(defaultValue="full") String preview,
                  @RequestParam(required=false) String sheet,@RequestParam(defaultValue="100") int rowLimit,
                  @RequestParam(defaultValue="false") boolean validate,@RequestParam MultiValueMap<String,MultipartFile> files)throws IOException{
        var parsed=parse(resolve(actor,code,plan));
        check(previewIndex>=0,"预览文件序号不能为负数");
        check(Set.of("none","selectedSheet","full").contains(preview)&&rowLimit>=1&&rowLimit<=100,"请检查 preview 和 rowLimit（1–100）");
        boolean selected=preview.equals("selectedSheet"),compact=!preview.equals("full");
        check(!selected||sheet!=null&&!sheet.isBlank(),"selectedSheet 需要 sheet 工作表名称");
        var parts=new LinkedMultiValueMap<String,MultipartFile>(files);
        var reference=parts.getFirst("reference");
        parts.remove("reference");
        if(reference!=null)check(files.get("reference").size()==1&&reference.getSize()<=20L*1024*1024&&Objects.toString(reference.getOriginalFilename(),"").toLowerCase(Locale.ROOT).endsWith(".xlsx"),"参考文件须为单份 xlsx（最多 20 MB）");
        var result=new LinkedHashMap<String,Object>();
        var who=owner(actor,code);
        var t=trial(who,parsed.plan(),parts,previewIndex,!preview.equals("none"),validate,reference,result);
        result.put("ok",t.ok());result.put("error",t.error());result.put("audit",t.audit());
        result.put("namingIssues",McpProtocol.namingIssues(parsed.plan()));
        result.put("planRef",cache.remember(who,parsed.text()));
        result.put("stages",compact?t.stages().stream().map(s->Map.of("name",s.name(),"count",s.count())).toList():t.stages());
        result.put("outputs",compact?t.outputs().stream().map(s->Map.of("sheet",s.sheet(),"count",s.count())).toList():t.outputs());
        result.put("fileCount",parsed.plan().split()==null?(t.ok()?1:0):t.files().size());
        if(!compact)result.put("files",t.files());
        if(t.workbook()!=null&&!preview.equals("none")){
            var pages=t.workbook().sheets().stream().filter(p->!selected||p.name().equals(sheet))
                    .map(p->new WorkbookView.Page(p.name(),p.widths(),p.lines().stream().limit(rowLimit).toList(),
                            p.truncated()||p.lines().size()>rowLimit)).toList();
            check(!pages.isEmpty(),"未找到指定工作表");
            result.put("workbook",new WorkbookView(pages));
        }
        return result;
    }

    // Only retained slots are added to the verification input. save receives the original uploads and keys separately.
    String retain(Authentication actor,FlowDraftService.Draft old,int count,MultiValueMap<String,MultipartFile> resolved)throws IOException{
        var lookup=drafts.lookup(actor,old.code(),old.id());
        var keys=new LinkedHashMap<String,Object>();
        var manifest=old.files();
        for(int i=0;i<Math.min(count,manifest.sources().size());i++){
            String slot="source"+i;
            if(resolved.containsKey(slot))continue;
            var group=manifest.sources().get(i);
            keys.put(slot,group.stream().map(FlowDraftService.Entry::key).toList());
            for(var file:group)resolved.add(slot,lookup.file(slot,"source",file.key()));
        }
        if(manifest.layout()!=null&&!resolved.containsKey("layout")){
            keys.put("layout",manifest.layout().key());
            resolved.add("layout",lookup.file("layout","layout",manifest.layout().key()));
        }
        if(manifest.reference()!=null&&!resolved.containsKey("reference"))keys.put("reference",manifest.reference().key());
        return json.writeValueAsString(keys);
    }
    @PostMapping("/sync-draft")
    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public Object sync(Authentication actor,@RequestParam String code,@RequestParam String title,
                @RequestParam(defaultValue="") String description,@RequestParam String plan,@RequestParam(required=false) String draftId,
                @RequestParam(defaultValue="SHARED") String visibility,@RequestParam(defaultValue="true") boolean verify,
                @RequestParam(defaultValue="true") boolean retainExisting,@RequestParam MultiValueMap<String,MultipartFile> files)throws IOException{
        access.requirePublisher(actor,code);
        check(!title.isBlank()&&title.length()<=80&&description.length()<=400,"标题须为 1–80 个字符，简介最多 400 个字符");
        check(Set.of("SHARED","RESTRICTED","PRIVATE").contains(visibility),"可见范围无效");
        var parsed=parse(resolve(actor,code,plan));
        var config=parsed.plan();
        var issues=McpProtocol.namingIssues(config);
        check(issues.isEmpty(),"NAMING_REQUIRED 未保存。"+McpProtocol.NAMING+" 需修改："+String.join("、",issues));
        for(var step:config.steps())check(McpProtocol.OPS.containsKey(step.op()),"未知加工步骤 "+step.op());
        var old=draftId==null?null:drafts.get(actor,code,draftId);
        var resolved=new LinkedMultiValueMap<String,MultipartFile>(files);
        var retained=old!=null&&retainExisting?retain(actor,old,config.sources().size(),resolved):null;
        resolved.remove("reference");
        boolean verified=verify&&resolved.keySet().stream().anyMatch(k->k.startsWith("source"));
        if(verified){
            var result=trial(owner(actor,code),config,resolved,0,false,false,null,new HashMap<>());
            check(result.ok(),result.error());
        }
        String chat=old!=null&&old.chat()!=null?old.chat().toString():json.writeValueAsString(Map.of("ui",Map.of(
                "notesOrigin","manual","view",resolved.containsKey("layout")?"final":"graph","section","steps")));
        var input=new FlowDraftService.Input(title,old==null?null:old.baseTemplateId(),old==null?0:old.baseRevision(),
                old==null?"import":old.choice(),visibility,description,parsed.text(),chat,old!=null&&old.assistantOpen(),retained);
        var saved=drafts.save(actor,code,draftId,input,files);
        audit.record(actor,code,"MCP_SYNC_DRAFT",saved.id(),"title="+title+" steps="+config.steps().size());
        return Map.of("draftId",saved.id(),"code",code,"title",title,"updatedAt",saved.updatedAt(),"verified",verified,
                "url","/#studio?code="+URLEncoder.encode(code,StandardCharsets.UTF_8)+"&draft="+saved.id());
    }

    record Template(long id,String name,String description,boolean hasLayout,int revision,String visibility,JsonNode plan){}
    private List<Template> visible(Authentication actor,String code,Long id){
        access.requirePublisher(actor,code);
        String user=access.username(actor);
        var sql="""
                SELECT f.id,f.name,f.description,f.layout_xlsx IS NOT NULL,f.revision,f.visibility,
                """+(id==null?"NULL":"f.definition")+"""
                 FROM flow_template f JOIN subject s ON s.id=f.subject_id WHERE s.code=? AND f.archived=FALSE
                """+FlowController.VISIBLE+(id==null?"":" AND f.id=?")+" ORDER BY f.id DESC";
        var args=new ArrayList<Object>(List.of(code,user,access.isAdmin(actor),user));
        if(id!=null)args.add(id);
        return db.query(sql,(r,i)->{
            try{return new Template(r.getLong(1),r.getString(2),r.getString(3),r.getBoolean(4),r.getInt(5),r.getString(6),
                    id==null?null:json.readTree(r.getString(7)));}
            catch(IOException e){throw new IllegalArgumentException("模板定义无法读取");}
        },args.toArray());
    }
    @GetMapping("/templates")
    Object templates(Authentication actor,@RequestParam String code){return visible(actor,code,null);}
    @GetMapping("/templates/{id}")
    Object template(Authentication actor,@RequestParam String code,@PathVariable long id){
        return visible(actor,code,id).stream().findFirst().orElseThrow(()->new IllegalArgumentException("未找到可用模板"));
    }
}
