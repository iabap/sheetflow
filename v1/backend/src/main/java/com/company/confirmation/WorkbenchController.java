package com.company.confirmation;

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
        try {return jxlsMode(templateMode)?com.company.confirmation.excel.JxlsTemplate.validate(template.getBytes()):com.company.confirmation.excel.AnchorTemplate.validate(template.getBytes());}
        catch (IOException | IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"母版不是受支持的普通 XLSX，请检查文件结构及附件"); }
    }

    @PostMapping(path="/schemes/template/preview", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<byte[]> previewTemplate(Authentication actor,@RequestParam long profileId,@RequestParam MultipartFile template,@RequestParam(defaultValue="ANCHOR_V1") String templateMode,@RequestParam(defaultValue="3") int rows) throws IOException {
        service.requireTemplatePublisher(actor,profileId); requireXlsx(template);
        try { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION,attachment("合成母版预览.xlsx"))
                .body(jxlsMode(templateMode)?com.company.confirmation.excel.JxlsTemplate.preview(template.getBytes(),rows):com.company.confirmation.excel.AnchorTemplate.preview(template.getBytes())); }
        catch (IOException | IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"无法生成样张，请先运行母版校验并核对公式和版式"); }
    }

    private static boolean jxlsMode(String mode){if(mode.equals("JXLS_3"))return true;if(mode.equals("ANCHOR_V1"))return false;throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"未知母版协议");}
    @GetMapping("/schemes/template/standard")
    ResponseEntity<byte[]> standard(Authentication actor,@RequestParam long profileId)throws IOException{
        service.requireTemplatePublisher(actor,profileId);try(var in=new org.springframework.core.io.ClassPathResource("templates/jxls-standard.xlsx").getInputStream()){
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(XLSX).header(HttpHeaders.CONTENT_DISPOSITION,attachment("JXLS标准合成母版.xlsx")).body(in.readAllBytes());}}
    private static void requireXlsx(MultipartFile f) {
        if (f.isEmpty() || f.getOriginalFilename()==null || !f.getOriginalFilename().toLowerCase(java.util.Locale.ROOT).endsWith(".xlsx")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请选择非空 .xlsx 母版");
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
    Object generate(Authentication actor, @PathVariable UUID id) throws IOException { return service.generate(actor,id); }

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
