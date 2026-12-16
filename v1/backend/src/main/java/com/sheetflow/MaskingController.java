package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.dao.DataAccessException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/me/masking")
class MaskingController {
    private final MaskingSettings masking;
    private final SecurityConfig.SubjectAccess access;

    MaskingController(MaskingSettings masking,SecurityConfig.SubjectAccess access){
        this.masking=masking;
        this.access=access;
    }

    private ResponseEntity<?> response(List<String> terms){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("terms",terms));
    }

    private String owner(Authentication actor,Map<String,String> query){
        if(!Set.of("_csrf").containsAll(query.keySet()))throw new IllegalArgumentException();
        return access.actorId(actor);
    }

    @GetMapping ResponseEntity<?> get(Authentication actor,@RequestParam Map<String,String> query){
        return response(masking.terms(owner(actor,query)));
    }

    @PutMapping ResponseEntity<?> put(Authentication actor,@RequestParam Map<String,String> query,@RequestBody JsonNode input){
        if(input.size()!=1||!input.has("terms"))throw new IllegalArgumentException();
        return response(masking.replace(owner(actor,query),input.get("terms")));
    }

    @ExceptionHandler({IllegalArgumentException.class,HttpMessageNotReadableException.class})
    ResponseEntity<?> invalid(){
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(Map.of("message","请只提交个人脱敏词，最多 100 项，每项 2–100 个字符，不能包含换行或控制字符。"));
    }

    @ExceptionHandler({IllegalStateException.class,DataAccessException.class})
    ResponseEntity<?> unavailable(){
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                .body(Map.of("message","暂时无法读取或保存个人脱敏词，请稍后重试。"));
    }
}
