package com.sheetflow;

import java.net.URI;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

@RestController
class LoginPage {
    private final boolean localTrial;
    private final boolean passwordLogin;

    LoginPage(Environment env) {
        localTrial = env.acceptsProfiles(Profiles.of(SecurityConfig.TRIAL_PROFILE));
        passwordLogin = SecurityConfig.usesPasswordLogin(env);
    }

    @GetMapping("/login")
    ResponseEntity<String> login(CsrfToken csrf, @RequestParam(required=false) String error) {
        if (!passwordLogin) return ResponseEntity.status(HttpStatus.FOUND).cacheControl(CacheControl.noStore())
                .location(URI.create("/oauth2/authorization/company")).build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                .cacheControl(CacheControl.noStore()).header("Content-Security-Policy",
                        "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
                .body("""
                    <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
                    <meta name="viewport" content="width=device-width,initial-scale=1"><title>登录 · SheetFlow</title>
                    <style>
                    *{box-sizing:border-box}
                    body{margin:0;padding:16px;background:#f4f6f5;color:#182f26;font:14px/1.6 system-ui;display:grid;place-items:center;min-height:100svh}
                    main{width:100%%;max-width:400px;background:white;border-radius:14px;padding:36px 30px 26px;border:1px solid #dfe6e2;box-shadow:0 10px 32px rgba(16,32,25,.07)}
                    main,footer{text-align:center}h1{font-size:24px;margin:6px 0 0}p,footer{color:#62756b;margin:4px 0 26px;font-size:13px}
                    label{display:block;text-align:left;margin:16px 0;font-weight:550}
                    input,button{width:100%%;font:inherit;padding:10px 12px;border-radius:7px;margin-top:6px}
                    input{border:1px solid #cddad3;font-weight:400}input:focus{outline:3px solid #d9eee5;border-color:#0f6b48}
                    button{background:#0f6b48;color:white;border:0;cursor:pointer;font-weight:600;transition:background .15s}
                    button:hover{background:#0a5438}footer{margin:22px 0 0;font-size:12px}
                    [role=alert]{color:#9c412d;background:#fff2ec;padding:8px;border-radius:6px}
                    </style></head><body><main>
                    <svg width="44" height="44" viewBox="0 0 24 24" aria-hidden="true"><rect width="24" height="24" rx="5" fill="#0f6b48"/>
                    <path d="M5 7h14M5 12h14M5 17h14M10 7v10" stroke="white" stroke-width="1.5"/></svg>
                    <h1>SheetFlow</h1><p>AI 驱动的通用 Excel 数据加工与文档生成平台</p>
                    %s
                    <form method="post" action="/login">
                    <input type="hidden" name="%s" value="%s">
                    <label>账号<input placeholder="请输入账号" name="username" value="%s" autocomplete="username" required></label>
                    <label>密码<input placeholder="请输入密码" name="password" type="password" autocomplete="current-password" required></label>
                    <button type="submit">登录工作台</button>
                    </form><footer>%s请使用管理员分配的账号</footer></main></body></html>
                    """.formatted(error == null ? "" : "<p role=\"alert\">账号或密码不正确。</p>",
                        HtmlUtils.htmlEscape(csrf.getParameterName()), HtmlUtils.htmlEscape(csrf.getToken()),
                        localTrial ? "trial" : "", localTrial ? "本机工作区 · " : ""));
    }
}
