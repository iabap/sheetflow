package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/me/tokens")
record ApiTokenController(ApiTokenService tokens) {
    @GetMapping Object list(Authentication actor){return tokens.list(actor);}
    @PostMapping Object create(Authentication actor,@RequestBody JsonNode input){
        var days=input.get("expiresDays");
        if(!input.path("name").isTextual())throw new IllegalArgumentException("请填写令牌名称");
        if(days!=null&&!days.isNull()&&(!days.isIntegralNumber()||!days.canConvertToInt()))
            throw new IllegalArgumentException("有效天数须为整数");
        return tokens.create(actor,input.get("name").textValue(),days==null||days.isNull()?null:days.intValue());
    }
    @DeleteMapping("/{id}") @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT) void revoke(Authentication actor,@PathVariable long id){
        tokens.revoke(actor,id);
    }
}
