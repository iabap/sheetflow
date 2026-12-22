package com.sheetflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Timestamp;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ApiTokenService {
    private final JdbcTemplate db;
    private final SecurityConfig.SubjectAccess access;
    private final AuditService audit;
    private final ObjectMapper json;
    private final SecureRandom random=new SecureRandom();
    private static final String OWNED="owner_by=? AND CAST(owner_by AS BINARY(512))=CAST(? AS BINARY(512))";
    private static final String ACTIVE="revoked=FALSE AND (expires_at IS NULL OR expires_at>CURRENT_TIMESTAMP(6))";

    ApiTokenService(JdbcTemplate db,SecurityConfig.SubjectAccess access,AuditService audit,ObjectMapper json){
        this.db=db;this.access=access;this.audit=audit;this.json=json;
    }
    record Metadata(long id,String name,String prefix,Instant createdAt,Instant lastUsedAt,Instant expiresAt,boolean revoked){}
    record Created(long id,String name,String prefix,String token,Instant createdAt,Instant expiresAt){}
    record Grants(boolean local,Set<String> groups){}
    record External(String owner,String displayName,Set<String> groups) implements Principal {
        public String getName(){return owner;}
    }
    private static String digest(String raw){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private String owner(Authentication actor){
        if(!access.designer(actor)&&access.groups(actor).stream().noneMatch(g->g.endsWith(":publisher")))
            throw new AccessDeniedException("需要设计者或发布权限");
        return access.username(actor);
    }
    private static Instant instant(ResultSet row,String field)throws SQLException{
        var time=row.getTimestamp(field);
        return time==null?null:time.toInstant();
    }
    List<Metadata> list(Authentication actor){
        String user=owner(actor);
        return db.query("SELECT id,name,token_prefix,created_at,last_used_at,expires_at,revoked FROM api_token WHERE "+OWNED+" ORDER BY id DESC",
                (r,i)->new Metadata(r.getLong(1),r.getString(2),r.getString(3),instant(r,"created_at"),
                        instant(r,"last_used_at"),instant(r,"expires_at"),r.getBoolean("revoked")),user,user);
    }
    @Transactional
    public Created create(Authentication actor,String name,Integer days){
        String user=owner(actor);
        if(name==null||name.isBlank()||name.length()>80)throw new IllegalArgumentException("令牌名称须为 1–80 个字符");
        if(days!=null&&(days<1||days>3650))throw new IllegalArgumentException("有效期须为 1–3650 天");
        name=name.strip();
        if(user.length()>128)throw new IllegalArgumentException("账号标识过长");
        var grants=new Grants(!(actor.getPrincipal() instanceof OidcUser),access.groups(actor));
        String snapshot;
        try{snapshot=json.writeValueAsString(grants);}
        catch(JsonProcessingException e){throw new IllegalStateException(e);}
        // Serialize issuance even for the first token. External identities have no account row.
        if(db.queryForList("SELECT id FROM app_user WHERE username=? FOR UPDATE",Long.class,user).isEmpty())
            db.queryForList("SELECT id FROM subject ORDER BY id LIMIT 1 FOR UPDATE",Long.class);
        if(db.queryForList("SELECT id FROM api_token WHERE "+OWNED+" AND "+ACTIVE+" FOR UPDATE",Long.class,user,user).size()>=10)
            throw new IllegalArgumentException("最多保留 10 个有效令牌，请先撤销不用的令牌");
        var bytes=new byte[32];
        random.nextBytes(bytes);
        String raw="sf_pat_"+Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String prefix=raw.substring(0,14),hash=digest(raw);
        Instant now=Instant.now(),expires=days==null?null:now.plus(Duration.ofDays(days));
        String display=access.displayName(actor);
        db.update("""
                INSERT INTO api_token(owner_by,display_name,name,token_prefix,token_hash,authorities_json,created_at,expires_at)
                VALUES(?,?,?,?,?,?,?,?)
                """,user,display.substring(0,display.offsetByCodePoints(0,Math.min(80,display.codePointCount(0,display.length())))),name,prefix,hash,snapshot,
                Timestamp.from(now),expires==null?null:Timestamp.from(expires));
        long id=db.queryForObject("SELECT id FROM api_token WHERE token_hash=?",Long.class,hash);
        audit.record(actor,null,"TOKEN_CREATE",Long.toString(id),"");
        return new Created(id,name,prefix,raw,now,expires);
    }
    @Transactional
    public void revoke(Authentication actor,long id){
        String user=owner(actor);
        if(db.update("UPDATE api_token SET revoked=TRUE WHERE id=? AND revoked=FALSE AND "+OWNED,id,user,user)!=1)
            throw new IllegalArgumentException("令牌不存在或已撤销");
        audit.record(actor,null,"TOKEN_REVOKE",Long.toString(id),"");
    }
    private record Stored(long id,String user,String display,String snapshot){}
    Authentication authenticate(String raw){
        if(raw==null||!raw.matches("sf_pat_[A-Za-z0-9_-]{43}"))return null;
        var row=db.query("SELECT id,owner_by,display_name,authorities_json FROM api_token WHERE token_hash=? AND "+ACTIVE,
                (r,i)->new Stored(r.getLong(1),r.getString(2),r.getString(3),r.getString(4)),digest(raw))
                .stream().findFirst().orElse(null);
        if(row==null)return null;
        Grants grants;
        try{grants=json.readValue(row.snapshot,Grants.class);}
        catch(JsonProcessingException e){return null;}
        var users=db.query("SELECT username,role,session_version,enabled FROM app_user WHERE username=?",
                (r,i)->r.getBoolean(4)?new SecurityConfig.LocalUser(r.getString(1),"",r.getString(2),r.getInt(3)):null,row.user);
        Authentication actor;
        if(grants.local||!users.isEmpty()){
            if(users.isEmpty()||users.get(0)==null)return null;
            var user=users.get(0);
            actor=UsernamePasswordAuthenticationToken.authenticated(user,null,user.getAuthorities());
        }else{
            var principal=new External(row.user,row.display,grants.groups);
            actor=UsernamePasswordAuthenticationToken.authenticated(principal,null,AuthorityUtils.createAuthorityList(grants.groups));
        }
        return db.update("UPDATE api_token SET last_used_at=CURRENT_TIMESTAMP(6) WHERE id=? AND "+ACTIVE,row.id)==1?actor:null;
    }
}
