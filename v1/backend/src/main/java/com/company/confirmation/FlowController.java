package com.company.confirmation;

import com.company.confirmation.excel.FlowEngine;
import com.company.confirmation.excel.FlowBatch;
import com.company.confirmation.excel.FlowStatementExample;
import com.company.confirmation.excel.FlowMasterExample;
import com.company.confirmation.excel.FlowLayout;
import com.company.confirmation.excel.FlowEngine.*;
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
    private static final MediaType XLSX=MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    FlowController(SecurityConfig.SubjectAccess access, JdbcTemplate db, ObjectMapper mapper, FlowAssistant assistant) {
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
    Object list(Authentication actor,@RequestParam String code) {
        access.requirePublisher(actor,code);
        return db.query("SELECT f.name,f.revision,f.definition,f.id,f.layout_xlsx IS NOT NULL FROM flow_template f JOIN subject s ON f.subject_id=s.id WHERE s.code=? ORDER BY f.id DESC",
                (r,i)->Map.of("name",r.getString(1),"revision",r.getInt(2),"definition",r.getString(3),"id",r.getLong(4),"hasLayout",r.getBoolean(5)),code);
    }
    private void requireMember(Authentication actor,String code) {
        if(!access.canSeeProfile(actor,code))throw new AccessDeniedException("无该主体模板使用权限");
    }
    record RunnableFlow(long id,String name,int revision,boolean hasLayout,String createdBy,java.time.Instant createdAt,
                        String instructions,List<Source> sources,int stepCount,int outputCount,int bindingCount,
                        boolean split,String splitField) {}
    @GetMapping("/runnable")
    List<RunnableFlow> runnable(Authentication actor,@RequestParam String code) {
        requireMember(actor,code);
        return db.query("""
                SELECT f.id,f.name,f.revision,f.layout_xlsx IS NOT NULL AS has_layout,f.created_by,f.created_at,f.definition
                FROM flow_template f JOIN subject s ON f.subject_id=s.id
                WHERE s.code=? ORDER BY f.name ASC,f.revision DESC
                """,(r,i)->{
            var plan=readPlan(r.getString("definition"));
            return new RunnableFlow(r.getLong("id"),r.getString("name"),r.getInt("revision"),r.getBoolean("has_layout"),
                    r.getString("created_by"),r.getTimestamp("created_at").toInstant(),Objects.toString(plan.instructions(),""),
                    plan.sources(),plan.steps().size(),plan.outputs().size(),plan.bindings()==null?0:plan.bindings().size(),
                    plan.split()!=null,plan.split()==null?"":plan.split().field());
        },code);
    }
    private record SavedFlow(Plan plan,byte[] layout,String filename) {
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
                SELECT f.name,f.revision,f.definition,f.layout_xlsx
                FROM flow_template f JOIN subject s ON f.subject_id=s.id WHERE s.code=? AND f.id=?
                """,(r,i)->{
            String name=r.getString("name").replaceAll("[\\p{Cc}\\p{Cf}<>:\"/\\\\|?*]","_");
            return new SavedFlow(readPlan(r.getString("definition")),r.getBytes("layout_xlsx"),name+"_v"+r.getInt("revision"));
        },code,id);
        check(found.size()==1,"未找到已保存的模板版本");
        return found.get(0);
    }
    @PostMapping("/run/{id}/trial")
    Object runTrial(Authentication actor,@RequestParam String code,@PathVariable long id,
                    @RequestParam(defaultValue="0") int previewIndex,
                    @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        var flow=saved(actor,code,id,files);
        return preview(flow.plan(),files,previewIndex,flow::template);
    }
    @PostMapping("/run/{id}/export")
    ResponseEntity<byte[]> runExport(Authentication actor,@RequestParam String code,@PathVariable long id,
                                      @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        var flow=saved(actor,code,id,files);
        return generate(flow.plan(),files,flow::template,flow.filename());
    }
    @GetMapping("/run/{id}/layout")
    ResponseEntity<byte[]> runLayout(Authentication actor,@RequestParam String code,@PathVariable long id) {
        requireMember(actor,code);
        return reference(code,id);
    }
    @PostMapping("/inspect")
    Object inspect(Authentication actor,@RequestParam String code,@RequestParam MultipartFile file,
                   @RequestParam(required=false) Integer sheetIndex,@RequestParam(required=false) Integer header) {
        access.requirePublisher(actor,code);
        String name=file.getOriginalFilename();
        check(name!=null&&name.toLowerCase(Locale.ROOT).endsWith(".xlsx")&&!file.isEmpty()&&file.getSize()<=5L*1024*1024,
                "请选择不超过 5 MB 的 .xlsx 数据文件");
        try{return FlowEngine.inspect(new Upload(name,file.getBytes()),sheetIndex,header);}
        catch(IOException e){throw new IllegalArgumentException("无法读取 "+name+"，请检查文件格式和工作表内容");}
    }
    @PostMapping("/layout")
    Object inspectLayout(Authentication actor,@RequestParam String code,@RequestParam MultipartFile layout) {
        access.requirePublisher(actor,code);
        try {
            return FlowLayout.inspect(layout.getBytes());
        } catch (IOException | RuntimeException ex) {
            throw new IllegalArgumentException("无法读取模板。请使用普通 .xlsx，移除宏、外链和嵌入对象后重试");
        }
    }
    @GetMapping("/layout/{id}")
    ResponseEntity<byte[]> loadLayout(Authentication actor,@RequestParam String code,@PathVariable long id) {
        access.requirePublisher(actor,code);
        return reference(code,id);
    }
    private ResponseEntity<byte[]> reference(String code,long id) {
        var layouts=db.query("SELECT f.layout_xlsx FROM flow_template f JOIN subject s ON f.subject_id=s.id WHERE s.code=? AND f.id=? AND f.layout_xlsx IS NOT NULL",
                (r,i)->r.getBytes(1),code,id);
        check(layouts.size()==1,"未找到已保存的 Excel 模板");
        return xlsx(layouts.get(0),"已保存版式.xlsx");
    }
    private FlowLayout layout(MultiValueMap<String,MultipartFile> files,Plan plan) {
        if(!files.containsKey("layout")){
            check(plan.bindings()==null || plan.bindings().isEmpty(),"请上传标注对应的 Excel 模板");
            return null;
        }
        var list=files.get("layout");
        check(list.size()==1 && !list.get(0).isEmpty(),"请选择一份 Excel 模板");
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
        check(plan!=null && plan.sources()!=null && plan.sources().size()<=16,"请指定 1–16 个数据源");
        var inputs=new ArrayList<List<Upload>>();
        int count=0;
        long size=0;
        for(int i=0;i<plan.sources().size();i++){
            var group=new ArrayList<Upload>();
            for(var f:files.getOrDefault("source"+i,List.of())){
                String name=f.getOriginalFilename();
                check(name!=null && name.length()<=255 && name.toLowerCase(Locale.ROOT).endsWith(".xlsx") && !f.isEmpty(),"请上传非空的 .xlsx 文件");
                check(++count<=32,"最多 32 份文件");
                size+=f.getSize();
                check(size<=15L*1024*1024,"文件合计最多 15 MB");
                group.add(new Upload(name,f.getBytes()));
            }
            inputs.add(group);
        }
        check(count+files.getOrDefault("layout",List.of()).size()==files.values().stream().mapToInt(List::size).sum(),"有文件未分配到数据源");
        return engine.run(plan,inputs);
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
        var engine=new FlowEngine();
        var result=process(engine,config,files);
        if(result.error()!=null)return result;
        try {
            var template=layout.get();
            if(config.split()!=null)return new FlowBatch(engine,config,template).preview(result,previewIndex);
            if(template==null)return new Preview(result.stages(),result.outputs(),null,engine.outputView());
            if(config.bindings()==null || config.bindings().isEmpty())return result;
            return new Preview(result.stages(),result.outputs(),null,template.preview(engine,config.bindings()));
        } catch (IllegalArgumentException e){
            return new Preview(result.stages(),result.outputs(),e.getMessage(),null);
        } catch (IOException | RuntimeException e){
            return new Preview(result.stages(),result.outputs(),"模板填充失败，请检查标注、公式和合并区域",null);
        }
    }
    @PostMapping("/export")
    ResponseEntity<byte[]> export(Authentication actor,@RequestParam String code,@RequestParam String plan,
                                   @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        access.requirePublisher(actor,code);
        var config=parse(plan);
        return generate(config,files,()->layout(files,config),config.split()==null?"加工结果":"批量导出");
    }
    private ResponseEntity<byte[]> generate(Plan config,MultiValueMap<String,MultipartFile> files,
                                             Supplier<FlowLayout> layout,String filename) throws IOException {
        var engine=new FlowEngine();
        var result=process(engine,config,files);
        check(result.error()==null,result.error());
        var template=layout.get();
        if(config.split()!=null){
            var bytes=new FlowBatch(engine,config,template).archive();
            return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip")).cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
                            .filename(filename+".zip",StandardCharsets.UTF_8).build().toString()).body(bytes);
        }
        return xlsx(template==null?engine.export():template.fill(engine,config.bindings()),filename+".xlsx");
    }
    @Transactional
    @PostMapping("/save")
    public Object save(Authentication actor,@RequestParam String code,@RequestParam String plan,
                       @RequestParam String name,@RequestParam int base,
                       @RequestParam MultiValueMap<String,MultipartFile> files) throws IOException {
        access.requirePublisher(actor,code);
        check(!name.isBlank() && name.length()<=80 && name.equals(name.strip()),"请填写模板名称，最多 80 字，首尾不留空格");
        var engine=new FlowEngine();
        var config=parse(plan);
        var result=process(engine,config,files);
        check(result.error()==null,result.error());
        var template=layout(files,config);
        if(config.split()!=null)new FlowBatch(engine,config,template).preview(result,0);
        else if(template!=null)template.fill(engine,config.bindings());
        Long id=db.queryForObject("SELECT id FROM subject WHERE code=? FOR UPDATE",Long.class,code);
        Integer latest=db.queryForObject("SELECT COALESCE(MAX(revision),0) FROM flow_template WHERE subject_id=? AND name=?",Integer.class,id,name);
        check(latest!=null && base==latest,"该名称已有更新版本，请重新打开或换名另存");
        db.update("INSERT INTO flow_template(subject_id,name,revision,definition,created_by,layout_xlsx) VALUES(?,?,?,?,?,?)",
                id,name,base+1,plan,access.actorId(actor),template==null?null:template.clean());
        return Map.of("revision",base+1);
    }
    @PostMapping(path="/agent",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<String> agent(Authentication actor,@RequestParam String code,@RequestBody JsonNode request) throws IOException {
        access.requirePublisher(actor,code);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(
                new MediaType("text","event-stream",StandardCharsets.UTF_8)).body(assistant.run(request));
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
