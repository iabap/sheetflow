package com.company.confirmation;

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

    LoginPage(Environment env) {
        localTrial = env.acceptsProfiles(Profiles.of(SecurityConfig.TRIAL_PROFILE));
    }

    @GetMapping("/login")
    ResponseEntity<String> login(CsrfToken csrf, @RequestParam(required=false) String error) {
        if (!localTrial) return ResponseEntity.status(HttpStatus.FOUND).cacheControl(CacheControl.noStore())
                .location(URI.create("/oauth2/authorization/company")).build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
                .cacheControl(CacheControl.noStore()).header("Content-Security-Policy",
                        "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
                .body("""
                    <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
                    <meta name="viewport" content="width=device-width,initial-scale=1"><title>本机试跑登录 · 询证函工作台</title>
                    <style>
                    body{margin:0;padding:4rem 1rem;background:#f4f6fa;color:#172640;font:16px system-ui}
                    main{max-width:26rem;margin:auto;background:white;border-radius:12px;padding:2rem;border:1px solid #dbe3ee}
                    label{display:block;margin:1rem 0}input{box-sizing:border-box;width:100%%;padding:.65rem;margin-top:.35rem}
                    button{padding:.7rem 1.1rem;background:#1453a3;color:white;border:0;border-radius:6px;font:inherit}
                    [role=alert]{color:#b42318}
                    </style></head><body><main>
                    <h1>本机试跑登录</h1><p>仅限合成数据；此页面不使用企业 SSO。</p>
                    %s
                    <form method="post" action="/login">
                    <input type="hidden" name="%s" value="%s">
                    <label>测试账号<input name="username" value="trial" autocomplete="username" required></label>
                    <label>密码<input name="password" type="password" autocomplete="current-password" required></label>
                    <button type="submit">登录工作台</button>
                    </form></main></body></html>
                    """.formatted(error == null ? "" : "<p role=\"alert\">账号或密码不正确。</p>",
                        HtmlUtils.htmlEscape(csrf.getParameterName()), HtmlUtils.htmlEscape(csrf.getToken())));
    }
}
