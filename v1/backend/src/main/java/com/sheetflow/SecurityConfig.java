package com.sheetflow;

import java.util.*;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.*;
import jakarta.servlet.http.*;

@Configuration
public class SecurityConfig {
    static final String TRIAL_PROFILE = "local-trial";
    static final String SERVER_PROFILE = "server-password";

    static boolean usesPasswordLogin(Environment env) {
        return env.acceptsProfiles(Profiles.of(TRIAL_PROFILE, SERVER_PROFILE));
    }

    @Bean
    SecurityFilterChain web(HttpSecurity http, Environment env, SubjectAccess access,
                            org.springframework.beans.factory.ObjectProvider<ApiTokenService> tokens) throws Exception {
        org.springframework.security.web.util.matcher.RequestMatcher bearer=req->
                req.getRequestURI().startsWith("/api/mcp/")&&Objects.toString(req.getHeader("Authorization"),"").startsWith("Bearer ");
        http.addFilterBefore(new OncePerRequestFilter() {
            @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)
                    throws java.io.IOException, ServletException {
                if("/api/mcp/rpc".equals(req.getServletPath())||"/api/mcp/rpc".equals(req.getRequestURI())){
                    String origin=req.getHeader("Origin");
                    if(origin!=null&&!origin.equals(org.springframework.web.servlet.support.ServletUriComponentsBuilder
                            .fromRequestUri(req).replacePath(null).build().toUriString())){
                        res.setStatus(403);
                        return;
                    }
                    if(!bearer.matches(req)){
                        res.setHeader("WWW-Authenticate","Bearer");
                        res.setStatus(401);
                        return;
                    }
                }
                chain.doFilter(req,res);
            }
        }, CsrfFilter.class);
        http.csrf(c->c.ignoringRequestMatchers(bearer));
        http.addFilterBefore(new OncePerRequestFilter() {
            @Override protected boolean shouldNotFilter(HttpServletRequest req){return !bearer.matches(req);}
            @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)
                    throws java.io.IOException, ServletException {
                var actor=tokens.getObject().authenticate(req.getHeader("Authorization").substring(7));
                if(actor==null){
                    res.setStatus(401);
                    res.setContentType("application/json;charset=UTF-8");
                    res.getWriter().write("{\"message\":\"访问令牌无效或已过期\"}");
                    return;
                }
                // Never mutate the context possibly loaded from a browser session.
                var context=SecurityContextHolder.createEmptyContext();
                context.setAuthentication(actor);
                SecurityContextHolder.setContext(context);
                try{chain.doFilter(req,res);}
                finally{SecurityContextHolder.clearContext();}
            }
        }, org.springframework.security.web.authentication.AnonymousAuthenticationFilter.class);
        http.authorizeHttpRequests(r -> r
                        .requestMatchers("/", "/index.html", "/assets/**", "/actuator/health", "/error", "/login").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .requestCache(c -> c.disable())
                .logout(l -> l.logoutSuccessHandler((req,res,a)->res.setStatus(200)));
        if (env.acceptsProfiles(Profiles.of(SERVER_PROFILE))) {
            http.addFilterBefore(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                        throws java.io.IOException, ServletException {
                    // The loopback health probe is the only plain HTTP request allowed.
                    boolean probe = "GET".equals(req.getMethod()) && "/actuator/health".equals(req.getRequestURI());
                    if (!req.isSecure() && !probe) {
                        res.setStatus(HttpServletResponse.SC_FORBIDDEN);
                        return;
                    }
                    if (req.isSecure() && req.getRequestURI().startsWith("/actuator")) {
                        res.setStatus(HttpServletResponse.SC_NOT_FOUND);
                        return;
                    }
                    chain.doFilter(req,res);
                }
            }, CsrfFilter.class);
        }
        if (usesPasswordLogin(env)) {
            http.formLogin(f -> f.loginPage("/login").failureUrl("/login?error").defaultSuccessUrl("/", true));
            http.addFilterBefore(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)
                        throws java.io.IOException, ServletException {
                    var actor=SecurityContextHolder.getContext().getAuthentication();
                    if(actor!=null && actor.getPrincipal() instanceof LocalUser user && !access.current(user)){
                        SecurityContextHolder.clearContext();
                        if(req.getSession(false)!=null)req.getSession().invalidate();
                        res.setStatus(401);
                        return;
                    }
                    chain.doFilter(req,res);
                }
            }, AuthorizationFilter.class);
        } else http.oauth2Login(o -> o.defaultSuccessUrl("/", true));
        return http.build();
    }

    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

    static class LocalUser extends User {
        final String role;
        final int sessionVersion;
        LocalUser(String username,String hash,String role,int sessionVersion){
            super(username,hash,org.springframework.security.core.authority.AuthorityUtils.createAuthorityList(
                    "ROLE_"+role));
            this.role=role;this.sessionVersion=sessionVersion;
        }
        static List<String> authorities(String role,List<String> subjects){
            var result=new ArrayList<String>();
            result.add("ROLE_"+role);
            for(String code:subjects){
                result.add("sheetflow:"+code+":operator");
                if(!"OPERATOR".equals(role))result.add("sheetflow:"+code+":publisher");
            }
            return result;
        }
    }

    @Bean
    @Profile(TRIAL_PROFILE + " & !" + SERVER_PROFILE)
    @DependsOnDatabaseInitialization
    UserDetailsService trialUser(Environment env, PasswordEncoder encoder, JdbcTemplate db,
                                 @Value("${sheetflow.local-trial.password:}") String password) {
        if (!"127.0.0.1".equals(env.getProperty("server.address"))
                || !"none".equalsIgnoreCase(env.getProperty("server.forward-headers-strategy"))) {
            throw new IllegalStateException("local-trial requires local binding and disabled forwarding headers");
        }
        var managed=db.queryForList("SELECT password_managed FROM app_user WHERE username='trial'",Boolean.class);
        if ((managed.isEmpty()||!managed.get(0))&&!password.matches("[!-~]{16,64}")) {
            throw new IllegalStateException("Set APP_TRIAL_PASSWORD to a unique password of 16–64 non-space ASCII characters");
        }
        if(managed.isEmpty())db.update("INSERT INTO app_user(username,display_name,password_hash,role) VALUES('trial','管理员',?,'ADMIN')",encoder.encode(password));
        else if(!managed.get(0))db.update("UPDATE app_user SET password_hash=? WHERE username='trial' AND password_managed=FALSE",encoder.encode(password));
        return passwordUsers(db);
    }

    @Bean
    @Profile(SERVER_PROFILE)
    @DependsOnDatabaseInitialization
    UserDetailsService serverUsers(Environment env, JdbcTemplate db) {
        if (env.acceptsProfiles(Profiles.of(TRIAL_PROFILE))
                || !"127.0.0.1".equals(env.getProperty("server.address"))
                || !"framework".equalsIgnoreCase(env.getProperty("server.forward-headers-strategy"))
                || !env.getProperty("server.servlet.session.cookie.secure", Boolean.class, false)
                || !env.getProperty("server.servlet.session.cookie.http-only", Boolean.class, false)) {
            throw new IllegalStateException("server-password requires a loopback HTTPS proxy and secure session cookies");
        }
        // Existing accounts only. Never provision or reset a trial administrator on a public server.
        return passwordUsers(db);
    }

    private UserDetailsService passwordUsers(JdbcTemplate db) {
        return name -> {
            return db.query("SELECT username,password_hash,role,session_version FROM app_user WHERE username=? AND enabled=TRUE",
                    (r,i)->new LocalUser(r.getString(1),r.getString(2),r.getString(3),r.getInt(4)),name)
                    .stream().findFirst().orElseThrow(()->new UsernameNotFoundException("账号或密码不正确"));
        };
    }

    @Bean
    SubjectAccess subjectAccess(@Value("${sheetflow.group-claim}") String claim, Environment env,
                                org.springframework.beans.factory.ObjectProvider<JdbcTemplate> db) {
        return new SubjectAccess(claim, usesPasswordLogin(env),db.getIfAvailable());
    }

    record SubjectAccess(String claim, boolean localTrial, JdbcTemplate db) {
        SubjectAccess(String claim,boolean localTrial){this(claim,localTrial,null);}
        boolean current(LocalUser user) {
            return db.queryForObject("SELECT COUNT(*) FROM app_user WHERE username=? AND enabled=TRUE AND role=? AND session_version=?",
                    Integer.class,user.getUsername(),user.role,user.sessionVersion)==1;
        }
        Set<String> groups(Authentication actor) {
            if (actor == null || !actor.isAuthenticated()) return Set.of();
            if(actor.getPrincipal() instanceof ApiTokenService.External external)return external.groups();
            if (actor.getPrincipal() instanceof OidcUser user) {
                if(localTrial || !(user.getClaims().get(claim) instanceof Collection<?> items))return Set.of();
                return items.stream().filter(String.class::isInstance).map(String.class::cast).collect(Collectors.toUnmodifiableSet());
            }
            if(!(actor instanceof UsernamePasswordAuthenticationToken))return Set.of();
            var granted=actor.getAuthorities().stream().map(a -> a.getAuthority()).collect(Collectors.toSet());
            if(db!=null){
                // Explicit test authorities must also respect a persisted subject restriction.
                if(!(actor.getPrincipal() instanceof LocalUser)&&!granted.contains("ROLE_ADMIN")&&
                        db.queryForObject("SELECT COUNT(*) FROM app_user WHERE username=? AND all_subjects=FALSE",Integer.class,actor.getName())>0){
                    var codes=new HashSet<>(db.queryForList("""
                            SELECT s.code FROM subject s JOIN app_user_subject a ON s.id=a.subject_id
                            JOIN app_user u ON u.id=a.user_id WHERE u.username=?
                            """,String.class,actor.getName()));
                    granted.removeIf(g->{
                        var parts=g.split(":",-1);
                        return parts.length==3&&Set.of("sheetflow","xzf").contains(parts[0])&&!codes.contains(parts[1]);
                    });
                }
                for(var role:List.of("ADMIN","DESIGNER","OPERATOR"))if(granted.contains("ROLE_"+role)){
                    granted.addAll(LocalUser.authorities(role,db.queryForList("""
                            SELECT s.code FROM subject s LEFT JOIN app_user u ON u.username=?
                            WHERE u.id IS NULL OR u.all_subjects=TRUE OR ?='ADMIN'
                               OR EXISTS (SELECT 1 FROM app_user_subject a WHERE a.user_id=u.id AND a.subject_id=s.id)
                            """,String.class,actor.getName(),role)));
                    break;
                }
            }
            return granted;
        }
        String actorId(Authentication actor) {
            if(actor!=null && actor.isAuthenticated()){
                if(actor.getPrincipal() instanceof ApiTokenService.External external)return external.owner();
                if(!localTrial && actor.getPrincipal() instanceof OidcUser user)return user.getSubject();
                if(actor instanceof UsernamePasswordAuthenticationToken)return "local:"+actor.getName();
            }
            throw new AccessDeniedException("无可审计的登录身份");
        }
        String username(Authentication actor){
            if(actor.getPrincipal() instanceof OidcUser)return actorId(actor);
            return actor.getName();
        }
        String displayName(Authentication actor){
            if(actor.getPrincipal() instanceof ApiTokenService.External external)return external.displayName();
            if(actor.getPrincipal() instanceof OidcUser user)return Objects.requireNonNullElse(user.getFullName(),user.getSubject());
            return db.queryForList("SELECT display_name FROM app_user WHERE username=?",String.class,username(actor))
                    .stream().findFirst().orElse(username(actor));
        }
        boolean isAdmin(Authentication a){
            if(a!=null&&a.getPrincipal() instanceof LocalUser user)return a.isAuthenticated()&&"ADMIN".equals(user.role);
            return groups(a).contains("ROLE_ADMIN");
        }
        boolean designer(Authentication a){
            if(a!=null&&a.getPrincipal() instanceof LocalUser user)return a.isAuthenticated()&&!"OPERATOR".equals(user.role);
            var roles=groups(a);
            return roles.contains("ROLE_ADMIN")||roles.contains("ROLE_DESIGNER");
        }
        void requireDesigner(Authentication a){
            if(!designer(a))throw new AccessDeniedException("需要设计者权限");
        }
        void requireAdmin(Authentication a){
            if(!isAdmin(a))throw new AccessDeniedException("需要管理员权限");
        }
        boolean canOperate(Authentication actor, String code) {
            var g = groups(actor);
            return g.contains("sheetflow:" + code + ":operator") || g.contains("xzf:" + code + ":operator");
        }
        boolean canPublish(Authentication actor, String code) {
            var g = groups(actor);
            return g.contains("sheetflow:" + code + ":publisher") || g.contains("xzf:" + code + ":publisher");
        }
        boolean canSeeProfile(Authentication actor, String code) {
            return canOperate(actor, code) || canPublish(actor, code);
        }
        void requireOperator(Authentication actor, String code) {
            if (!canOperate(actor, code)) throw new AccessDeniedException("无该主体操作权限");
        }
        void requirePublisher(Authentication actor, String code) {
            if (!canPublish(actor, code)) throw new AccessDeniedException("无该主体方案发布权限");
        }
    }
}
