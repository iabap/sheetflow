package com.company.confirmation;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.MethodParameter;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

@RestControllerAdvice(assignableTypes=WorkbenchController.class)
class AccessDetails implements ResponseBodyAdvice<Object> {
    private final SecurityConfig.SubjectAccess access;
    AccessDetails(SecurityConfig.SubjectAccess access){this.access=access;}
    public boolean supports(MethodParameter p,Class<? extends HttpMessageConverter<?>> type){
        return p.getMethod()!=null && p.getMethod().getName().equals("access");
    }
    public Object beforeBodyWrite(Object body,MethodParameter p,MediaType media,Class<? extends HttpMessageConverter<?>> type,
                                  ServerHttpRequest request,ServerHttpResponse response){
        var a=(Authentication)request.getPrincipal();
        var grants=(Map<?,?>)body;
        var publishers=(Collection<?>)grants.get("publishers");
        String role=access.isAdmin(a)?"ADMIN":!publishers.isEmpty()?"DESIGNER":"OPERATOR";
        return Map.of("operators",grants.get("operators"),"publishers",publishers,"isAdmin",access.isAdmin(a),
                "user",Map.of("username",access.username(a),"displayName",access.displayName(a),"role",role),
                "local",access.localTrial(),"manageSettings",access.designer(a));
    }
}

@RestControllerAdvice(assignableTypes={UserController.class,SerialController.class,ModelController.class,FlowRunService.class})
class PlatformErrors {
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> invalid(IllegalArgumentException ex){
        return ResponseEntity.badRequest().body(Map.of("message",Objects.toString(ex.getMessage(),"输入无效")));
    }
    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    ResponseEntity<?> duplicate(){
        return ResponseEntity.badRequest().body(Map.of("message","账号或规则编码已存在"));
    }
}

@RestController
@RequestMapping("/api/users")
class UserController {
    private final JdbcTemplate db;
    private final SecurityConfig.SubjectAccess access;
    private final PasswordEncoder encoder;
    UserController(JdbcTemplate db,SecurityConfig.SubjectAccess access,PasswordEncoder encoder){
        this.db=db;this.access=access;this.encoder=encoder;
    }
    record UserEdit(String username,String displayName,String password,String role,Boolean enabled) {
        void validate(){
            if(displayName==null||displayName.isBlank()||displayName.length()>80)throw new IllegalArgumentException("请填写显示姓名，最多 80 字");
            if(role==null||!Set.of("ADMIN","DESIGNER","OPERATOR").contains(role))throw new IllegalArgumentException("请选择有效角色");
        }
    }
    record PasswordChange(String currentPassword,String newPassword){}
    private String hash(String value){
        if(value==null||value.isBlank()||value.length()<8||value.getBytes(StandardCharsets.UTF_8).length>72)
            throw new IllegalArgumentException("密码至少 8 个字符，最多 72 字节");
        return encoder.encode(value);
    }
    @GetMapping Object list(Authentication a){
        access.requireAdmin(a);
        return db.query("SELECT id,username,display_name,role,enabled,created_by,created_at FROM app_user ORDER BY id",
                (r,i)->Map.of("id",r.getLong(1),"username",r.getString(2),"displayName",r.getString(3),"role",r.getString(4),
                        "enabled",r.getBoolean(5),"createdBy",r.getString(6),"createdAt",r.getTimestamp(7).toInstant()));
    }
    @PostMapping Object create(Authentication a,@RequestBody UserEdit u){
        access.requireAdmin(a);
        u.validate();
        if(u.username==null||!u.username.matches("[a-zA-Z0-9._-]{2,40}"))throw new IllegalArgumentException("账号为 2–40 位字母、数字、点、下划线或横线");
        db.update("INSERT INTO app_user(username,display_name,password_hash,role,created_by,password_managed) VALUES(?,?,?,?,?,TRUE)",
                u.username,u.displayName.strip(),hash(u.password),u.role,access.username(a));
        return Map.of("id",db.queryForObject("SELECT id FROM app_user WHERE username=?",Long.class,u.username));
    }
    @Transactional
    @PutMapping("/{id}") public Object update(Authentication a,@PathVariable long id,@RequestBody UserEdit u){
        access.requireAdmin(a);
        u.validate();
        if(u.enabled==null)throw new IllegalArgumentException("请选择账号状态");
        var admins=db.queryForList("SELECT id FROM app_user WHERE enabled=TRUE AND role='ADMIN' ORDER BY id FOR UPDATE",Long.class);
        if(admins.equals(List.of(id))&&(!u.enabled||!u.role.equals("ADMIN")))throw new IllegalArgumentException("必须保留至少一位启用的管理员");
        if(db.update("UPDATE app_user SET display_name=?,role=?,enabled=? WHERE id=?",u.displayName.strip(),u.role,u.enabled,id)==0)
            throw new IllegalArgumentException("账号不存在");
        if(u.password!=null&&!u.password.isEmpty())
            db.update("UPDATE app_user SET password_hash=?,password_managed=TRUE WHERE id=?",hash(u.password),id);
        return Map.of("id",id);
    }
    @Transactional
    @PostMapping("/me/password") public Object change(Authentication a,@RequestBody PasswordChange change){
        if(!access.localTrial())throw new IllegalArgumentException("请在企业登录系统修改密码");
        String name=access.username(a);
        var old=db.queryForObject("SELECT password_hash FROM app_user WHERE username=? FOR UPDATE",String.class,name);
        if(change.currentPassword==null||!encoder.matches(change.currentPassword,old))throw new IllegalArgumentException("当前密码不正确");
        db.update("UPDATE app_user SET password_hash=?,password_managed=TRUE WHERE username=?",hash(change.newPassword),name);
        return Map.of("ok",true);
    }
}
