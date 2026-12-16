package com.sheetflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Personal rules are shared by a user's model calls, never by their templates. */
@Service
class MaskingSettings {
    private static final Pattern UNSAFE=Pattern.compile("[\\p{Cc}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private final JdbcTemplate db;
    private final SecretBox secrets;
    private final ObjectMapper json;

    MaskingSettings(JdbcTemplate db,SecretBox secrets,ObjectMapper json){
        this.db=db;
        this.secrets=secrets;
        this.json=json;
    }

    // OIDC subjects need not exist in app_user, and must remain case sensitive
    // even on databases using MySQL's default case-insensitive collation.
    private static byte[] owner(String actorId){
        if(actorId==null||actorId.isBlank())throw new IllegalStateException("缺少脱敏配置所属账号");
        return actorId.getBytes(StandardCharsets.UTF_8);
    }

    List<String> terms(String actorId){
        var rows=db.queryForList("SELECT encrypted_terms FROM user_masking WHERE owner_name=?",String.class,owner(actorId));
        if(rows.isEmpty())return List.of();
        try{
            String ciphertext=rows.get(0);
            String plaintext=secrets.decrypt(ciphertext);
            // SecretBox supports legacy plaintext model keys. These rules have
            // no legacy format, so never accept plaintext or a swapped record.
            if(plaintext!=null&&!plaintext.equals(ciphertext)){
                var payload=json.readTree(plaintext);
                if(actorId.equals(payload.path("owner").textValue())){
                    var values=normalize(payload.path("terms"));
                    if(!values.isEmpty())return values;
                }
            }
        }catch(JsonProcessingException|IllegalArgumentException|IllegalStateException invalid){
            // Never forward parser errors containing a portion of the decrypted input.
        }
        throw new IllegalStateException("无法读取个人脱敏词");
    }

    List<String> replace(String actorId,JsonNode terms){
        var id=owner(actorId);
        var values=normalize(terms);
        if(values.isEmpty()){
            db.update("DELETE FROM user_masking WHERE owner_name=?",id);
        }else{
            var payload=json.createObjectNode().put("owner",actorId);
            payload.set("terms",json.valueToTree(values));
            String ciphertext=secrets.encrypt(payload.toString());
            db.update("""
                    INSERT INTO user_masking(owner_name,encrypted_terms) VALUES(?,?)
                    ON DUPLICATE KEY UPDATE encrypted_terms=?
                    """,id,ciphertext,ciphertext);
        }
        return values;
    }

    private static List<String> normalize(JsonNode terms){
        if(!terms.isArray()||terms.size()>100)throw new IllegalArgumentException();
        var values=new LinkedHashSet<String>();
        for(var item:terms){
            if(!item.isTextual()||UNSAFE.matcher(item.textValue()).find())throw new IllegalArgumentException();
            var value=item.textValue().strip();
            int length=value.codePointCount(0,value.length());
            if(length<2||length>100)throw new IllegalArgumentException();
            values.add(value);
        }
        return List.copyOf(values);
    }
}
