package com.sheetflow;

import com.sheetflow.excel.WorkbookView;
import com.sheetflow.excel.TemplateEditor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.FileSystemResource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class WorkbenchController {
    private static final MediaType XLSX = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private final Workbench service;

    WorkbenchController(Workbench service) { this.service = service; }

    @GetMapping("/access") Object access(Authentication a){return service.permissions(a);}
    @GetMapping("/subjects") Object subjects(Authentication a){return service.subjects(a);}
    @PostMapping("/subjects") @ResponseStatus(HttpStatus.CREATED) Object add(Authentication a,@RequestParam String code,@RequestParam String name){service.addSubject(a,code,name);return Map.of("code",code);}
    @GetMapping("/profiles/{id}/versions") Object versions(Authentication a,@PathVariable long id){return service.versions(a,id);}
    @PostMapping("/schemes/sample-headers") Object headers(Authentication a,@RequestParam long profileId,@RequestParam String kind,@RequestParam MultipartFile file)throws IOException{requireXlsx(file); return service.headers(a,profileId,kind,file.getBytes(),true);}
    @PostMapping("/batches/inspect") Object inspect(Authentication a,@RequestParam long profileId,@RequestParam String kind,@RequestParam MultipartFile file)throws IOException{requireXlsx(file);return service.headers(a,profileId,kind,file.getBytes(),false);}
    @GetMapping("/csrf")
    ResponseEntity<Map<String,String>> csrf(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("headerName", token.getHeaderName(), "token", token.getToken()));
    }

    @GetMapping("/profiles")
    Object profiles(Authentication actor) { return service.profiles(actor); }

    @GetMapping("/profiles/{id}/logo")
    ResponseEntity<FileSystemResource> logo(Authentication actor, @PathVariable long id) throws IOException {
        return file(service.logo(actor,id), MediaType.IMAGE_PNG, null);
    }

    @PostMapping(path="/profiles/{id}/versions", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Object publish(Authentication actor, @PathVariable long id,
                   @RequestParam String subjectName, @RequestParam String title, @RequestParam(required=false) String address,
                   @RequestParam(required=false) String contact, @RequestParam String accounts,
                   @RequestParam(required=false) String columns, @RequestParam(required=false) MultipartFile logo,
                   @RequestParam(required=false) MultipartFile template, @RequestParam(required=false) String templateMode,@RequestParam(required=false) String rules) throws IOException {
        if (templateMode != null || rules!=null) {
            service.requireTemplatePublisher(actor,id);
            if (template != null) requireXlsx(template);
            return service.publishMode(actor,id,subjectName,title,address,contact,accounts,columns,optional(logo),optional(template),templateMode,rules);
        }
        return service.publish(actor,id,subjectName,title,address,contact,accounts,columns,optional(logo),optional(template));
    }

    @PostMapping(path="/schemes/template/validate", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    Object validateTemplate(Authentication actor,@RequestParam long profileId,@RequestParam MultipartFile template,@RequestParam(defaultValue="ANCHOR_V1") String templateMode) throws IOException {
        service.requireTemplatePublisher(actor,profileId); requireXlsx(template);
        try {return jxlsMode(templateMode)?com.sheetflow.excel.JxlsTemplate.validate(template.getBytes()):com.sheetflow.excel.AnchorTemplate.validate(template.getBytes());}
        catch (IOException | IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"模板不是受支持的普通 XLSX，请检查文件结构及附件"); }
    }

    @PostMapping(path="/schemes/template/preview", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<byte[]> previewTemplate(Authentication actor, @RequestParam long profileId,
            @RequestParam(required=false) MultipartFile template, @RequestParam(defaultValue="false") boolean published,
            @RequestParam(defaultValue="ANCHOR_V1") String templateMode, @RequestParam(defaultValue="3") int rows) throws IOException {
        byte[] bytes = previewSource(actor, profileId, template, templateMode, published);
        try { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION,attachment("询证函预览样张.xlsx"))
                .body(jxlsMode(templateMode)?com.sheetflow.excel.JxlsTemplate.preview(bytes,rows):com.sheetflow.excel.AnchorTemplate.preview(bytes)); }
        catch (IOException | IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"无法生成样张，请先运行模板校验并核对公式和版式"); }
    }

    private static boolean jxlsMode(String mode){if(mode.equals("JXLS_3"))return true;if(mode.equals("ANCHOR_V1"))return false;throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"不支持此模板格式");}
    private static byte[] standardBytes() throws IOException {
        try (var in = new org.springframework.core.io.ClassPathResource("templates/jxls-standard.xlsx").getInputStream()) {
            return in.readAllBytes();
        }
    }

    @GetMapping("/schemes/template/standard")
    ResponseEntity<byte[]> standard(Authentication actor, @RequestParam long profileId) throws IOException {
        service.requireTemplatePublisher(actor, profileId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, attachment("询证函标准模板.xlsx")).body(standardBytes());
    }

    @PostMapping(path="/schemes/template/view", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<WorkbookView> viewTemplate(Authentication actor, @RequestParam long profileId,
            @RequestParam(required=false) MultipartFile template, @RequestParam String templateMode,
            @RequestParam(defaultValue="false") boolean published, @RequestParam(defaultValue="false") boolean markup,
            @RequestParam(defaultValue="3") int rows) throws IOException {
        byte[] bytes = previewSource(actor, profileId, template, templateMode, published);
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(WorkbookView.create(bytes, jxlsMode(templateMode), rows, markup));
        } catch (IOException | IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无法预览，请核对模板格式、批注和公式");
        }
    }

    @PostMapping(path="/schemes/trial", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<Workbench.Trial> trial(Authentication actor, @RequestParam long profileId,
            @RequestParam String subjectName, @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate cutoff,
            @RequestParam String columns, @RequestParam String accounts, @RequestParam String rules,
            @RequestParam(required=false) MultipartFile ar, @RequestParam(required=false) MultipartFile ledger,
            @RequestParam(required=false) MultipartFile template, @RequestParam(defaultValue="false") boolean published) throws IOException {
        byte[] source = previewSource(actor, profileId, template, "JXLS_3", published);
        if (ar != null) requireXlsx(ar);
        if (ledger != null) requireXlsx(ledger);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.trial(actor, profileId, subjectName,
                cutoff, optional(ar), optional(ledger), columns, accounts, rules, source));
    }

    @PostMapping(path="/schemes/template/layout", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<byte[]> importLayout(Authentication actor, @RequestParam long profileId,
            @RequestParam MultipartFile template) throws IOException {
        service.requireTemplatePublisher(actor, profileId);
        requireXlsx(template);
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(XLSX)
                    .body(TemplateEditor.layout(template.getBytes()));
        } catch (IOException | RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无法导入版式，请检查是否有外部链接、宏、加密或不支持的工作表内容");
        }
    }

    @PostMapping(path="/schemes/template/edit", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<byte[]> editTemplate(Authentication actor, @RequestParam long profileId,
            @RequestParam(required=false) MultipartFile template, @RequestParam(defaultValue="false") boolean published,
            @RequestPart("edits") java.util.List<TemplateEditor.Edit> edits) throws IOException {
        byte[] source = previewSource(actor, profileId, template, "JXLS_3", published);
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(XLSX)
                    .body(TemplateEditor.apply(source, edits));
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无法修改该单元格，请检查模板结构和标注位置");
        }
    }

    private byte[] previewSource(Authentication actor, long profileId, MultipartFile template,
                                 String mode, boolean published) throws IOException {
        if (published && template == null) return service.publishedTemplate(actor, profileId, mode);
        service.requireTemplatePublisher(actor, profileId);
        if (published || (template == null && !jxlsMode(mode)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请指定一份模板");
        if (template == null) return standardBytes();
        requireXlsx(template);
        return template.getBytes();
    }

    private static void requireXlsx(MultipartFile f) {
        if (f.isEmpty() || f.getOriginalFilename()==null || !f.getOriginalFilename().toLowerCase(java.util.Locale.ROOT).endsWith(".xlsx")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请选择非空 .xlsx 模板");
    }

    @PostMapping(path="/batches", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Object create(Authentication actor, @RequestParam long profileId,
                  @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate cutoff,
                  @RequestParam MultipartFile ar,@RequestParam MultipartFile ledger,@RequestParam(required=false) String remark,@RequestParam(required=false) String adHocColumnMapping) throws IOException {
        requireXlsx(ar);requireXlsx(ledger);
        return service.create(actor,profileId,cutoff,ar.getBytes(),ledger.getBytes(),remark,adHocColumnMapping);
    }

    @GetMapping("/batches")
    Object batches(Authentication actor,@RequestParam(required=false) String subject,@RequestParam(required=false) String status,@RequestParam(required=false) String keyword) { return service.batches(actor,subject,status,keyword); }

    @GetMapping("/batches/{id}/exports/{kind}") ResponseEntity<byte[]> export(Authentication actor,@PathVariable UUID id,@PathVariable String kind)throws IOException{
        byte[] bytes=service.export(actor,id,kind);return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(XLSX).header(HttpHeaders.CONTENT_DISPOSITION,attachment(kind.equals("register")?"内测发函台账.xlsx":"异常明细.xlsx")).body(bytes);
    }

    @GetMapping("/batches/{id}")
    Object detail(Authentication actor, @PathVariable UUID id) { return service.detail(actor,id); }

    @PostMapping("/batches/{id}/generate")
    Object generate(Authentication actor, @PathVariable UUID id) throws IOException {
        try {
            return service.generate(actor, id);
        } catch (com.sheetflow.excel.JxlsTemplate.PrecisionException e) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage(), e);
        }
    }

    @GetMapping("/batches/{id}/download")
    ResponseEntity<FileSystemResource> download(Authentication actor, @PathVariable UUID id) throws IOException {
        return file(service.download(actor,id), MediaType.parseMediaType("application/zip"), "询证函-试跑-" + id + ".zip");
    }

    @GetMapping("/samples/{kind}")
    ResponseEntity<byte[]> sample(@PathVariable String kind) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, attachment("synthetic-" + kind + ".xlsx")).body(service.sample(kind));
    }

    private static byte[] optional(MultipartFile f) throws IOException { return f == null || f.isEmpty() ? null : f.getBytes(); }
    private static String attachment(String name) { return ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString(); }
    private static ResponseEntity<FileSystemResource> file(Path path, MediaType type, String name) throws IOException {
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type).contentLength(Files.size(path));
        if (name != null) response.header(HttpHeaders.CONTENT_DISPOSITION, attachment(name));
        return response.body(new FileSystemResource(path));
    }

    @ExceptionHandler(Workbench.MappingRequired.class)
    ResponseEntity<?> mappingError(Workbench.MappingRequired e){return ResponseEntity.unprocessableEntity().body(Map.of("code","HEADER_MAPPING_REQUIRED","message",e.getMessage(),"sample",e.sample));}

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String,String>> businessError(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("message",e.getReason() == null ? "请求未完成" : e.getReason()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Map<String,String>> uploadError() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("message","上传文件超过大小限制"));
    }
}
