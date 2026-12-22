package com.sheetflow;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/flows/drafts")
class FlowDraftController {
    private final FlowDraftService drafts;
    private final SecurityConfig.SubjectAccess access;
    @Autowired(required=false) private FlowFileStore store;
    FlowDraftController(FlowDraftService drafts,SecurityConfig.SubjectAccess access){
        this.drafts=drafts;this.access=access;
    }
    @GetMapping
    Object list(Authentication actor,@RequestParam String code){return drafts.list(actor,code);}
    @GetMapping("/{id}")
    Object get(Authentication actor,@RequestParam String code,@PathVariable String id){return drafts.get(actor,code,id);}
    @GetMapping("/{id}/files/{fileKey}")
    ResponseEntity<FileSystemResource> download(Authentication actor,@RequestParam String code,@PathVariable String id,@PathVariable String fileKey){
        var file=drafts.download(actor,code,id,fileKey);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(file.name(),StandardCharsets.UTF_8).build().toString())
                .body(new FileSystemResource(file.path()));
    }
    @PostMapping({"","/{id}"})
    Object save(Authentication actor,@RequestParam String code,@PathVariable(required=false) String id,
                @RequestParam(defaultValue="") String title,@RequestParam(required=false) Long baseTemplateId,
                @RequestParam(defaultValue="0") int baseRevision,@RequestParam(defaultValue="import") String choice,
                @RequestParam(defaultValue="SHARED") String visibility,@RequestParam(defaultValue="") String description,
                @RequestParam String plan,@RequestParam(required=false) String chat,
                @RequestParam(defaultValue="false") boolean assistantOpen,@RequestParam(required=false) String retainFiles,
                @RequestParam MultiValueMap<String,MultipartFile> files)throws IOException{
        access.requirePublisher(actor,code);
        var input=new FlowDraftService.Input(title,baseTemplateId,baseRevision,choice,visibility,description,plan,chat,assistantOpen,retainFiles);
        return drafts.save(actor,code,id,input,store==null?files:store.resolve(access.username(actor),code,files,sourceId->drafts.lookup(actor,code,sourceId)));
    }
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Authentication actor,@RequestParam String code,@PathVariable String id){drafts.delete(actor,code,id);}

    @ExceptionHandler(FlowFileStore.Expired.class)
    ResponseEntity<?> expired(FlowFileStore.Expired expired){
        return ResponseEntity.status(HttpStatus.GONE).body(Map.of("code","UPLOAD_EXPIRED","missing",expired.missing,"message","临时文件已过期，请重新选择文件"));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException ex){
        return ResponseEntity.badRequest().body(Map.of("message",Objects.toString(ex.getMessage(),"草稿无效")));
    }
}
