package com.company.confirmation;

import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

@Configuration
public class SecurityConfig {
    static final String TRIAL_PROFILE = "local-trial";
    private static final String TRIAL_USER = "trial";
    private static final Set<String> TRIAL_GROUPS = Set.of("xzf:DEMO:operator", "xzf:DEMO:publisher");

    @Bean
    SecurityFilterChain web(HttpSecurity http, Environment env) throws Exception {
        http.authorizeHttpRequests(r -> r
                        .requestMatchers("/", "/index.html", "/assets/**", "/actuator/health", "/error", "/login").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .requestCache(c -> c.disable())
                .logout(l -> l.logoutSuccessUrl("/"));
        if (env.acceptsProfiles(Profiles.of(TRIAL_PROFILE))) {
            http.formLogin(f -> f.loginPage("/login").failureUrl("/login?error").defaultSuccessUrl("/", true));
        } else {
            http.oauth2Login(o -> o.defaultSuccessUrl("/", true));
        }
        return http.build();
    }

    @Bean
    @Profile(TRIAL_PROFILE)
    PasswordEncoder trialPasswordEncoder() { return new BCryptPasswordEncoder(12); }

    @Bean
    @Profile(TRIAL_PROFILE)
    UserDetailsService trialUser(Environment env, PasswordEncoder trialPasswordEncoder,
                                 @Value("${confirmation.local-trial.password:}") String password) {
        if (!"127.0.0.1".equals(env.getProperty("server.address"))
                || !"none".equalsIgnoreCase(env.getProperty("server.forward-headers-strategy"))) {
            throw new IllegalStateException("local-trial requires local binding and disabled forwarding headers");
        }
        if (!password.matches("[!-~]{16,64}")) {
            throw new IllegalStateException("Set APP_TRIAL_PASSWORD to a unique password of 16–64 non-space ASCII characters");
        }
        return new InMemoryUserDetailsManager(User.withUsername(TRIAL_USER)
                .password(trialPasswordEncoder.encode(password))
                .authorities(TRIAL_GROUPS.toArray(String[]::new)).build());
    }

    @Bean
    SubjectAccess subjectAccess(@Value("${confirmation.group-claim}") String claim, Environment env) {
        return new SubjectAccess(claim, env.acceptsProfiles(Profiles.of(TRIAL_PROFILE)));
    }

    record SubjectAccess(String claim, boolean localTrial) {
        private boolean trialActor(Authentication actor) {
            return localTrial && actor instanceof UsernamePasswordAuthenticationToken && actor.isAuthenticated()
                    && TRIAL_USER.equals(actor.getName());
        }

        Set<String> groups(Authentication actor) {
            if (actor == null || !actor.isAuthenticated() || actor instanceof AnonymousAuthenticationToken) return Set.of();
            if (trialActor(actor)) {
                return actor.getAuthorities().stream().map(a -> a.getAuthority()).filter(TRIAL_GROUPS::contains)
                        .collect(Collectors.toUnmodifiableSet());
            }
            if (localTrial || !(actor.getPrincipal() instanceof OidcUser user)) return Set.of();
            Object value = user.getClaims().get(claim);
            if (!(value instanceof Collection<?> items)) return Set.of();
            return items.stream().filter(String.class::isInstance).map(String.class::cast).collect(Collectors.toUnmodifiableSet());
        }

        String actorId(Authentication actor) {
            if (trialActor(actor)) return "local:" + actor.getName();
            if (!localTrial && actor != null && actor.isAuthenticated() && actor.getPrincipal() instanceof OidcUser user) {
                return user.getSubject();
            }
            throw new AccessDeniedException("无可审计的登录身份");
        }

        boolean canOperate(Authentication actor, String code) {
            return groups(actor).contains("xzf:" + code + ":operator");
        }

        boolean canPublish(Authentication actor, String code) {
            return groups(actor).contains("xzf:" + code + ":publisher");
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
