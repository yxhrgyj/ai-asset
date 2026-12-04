package com.company.aiasset.security;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import com.company.aiasset.user.User;
import com.company.aiasset.user.UserRepository;

import static com.company.aiasset.security.ApiTokenService.*;

@Configuration
public class SecurityConfig {
    private static final String[] ASSET_DETAIL_ROUTES = {
            "/api/assets", "/api/assets/{id}", "/api/assets/{id}/rule-items",
            "/api/assets/{id}/files/{fileId}"
    };
    private static final String[] PROJECT_READ_ROUTES = {
            "/api/projects", "/api/projects/{id}", "/api/projects/{id}/rules",
            "/api/projects/{id}/merged-rules", "/api/projects/{id}/merged-rules/markdown",
            "/api/projects/{id}/assets", "/api/projects/{id}/manifest", "/api/projects/{id}/bundle"
    };

    private final UserRepository users;
    private final ApiTokenService tokens;

    public SecurityConfig(UserRepository users, ApiTokenService tokens) {
        this.users = users;
        this.tokens = tokens;
    }

    /**
     * bcrypt。Spring Security 的默认选择，也是方案文档 5.5「档一」要求现在就做对的项。
     * 若先存明文再迁移，需要让全公司改一次口令。
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        var sessionOnly = sessionOrScope(null);
        var assetRead = sessionOrScope(ASSETS_READ);
        var assetPublish = sessionOrScope(ASSETS_PUBLISH);
        var assetDetail = AuthorizationManagers.anyOf(assetRead, assetPublish);
        var projectRead = sessionOrScope(PROJECTS_READ);
        var mcpRead = sessionOrScope(MCP_READ);
        http
            // 必须在鉴权判定之前把会话还原成 Authentication，否则 authenticated() 恒为 false。
            //
            // 注册位置是 AnonymousAuthenticationFilter 之前，不是 AuthorizationFilter 之前：
            // 后者位于匿名过滤器下游，等我们执行时 SecurityContext 里已经被塞了一个
            // AnonymousAuthenticationToken，"没有 Authentication 才还原"的判断永不成立，
            // 结果带着有效会话 Cookie 访问 /api/** 一样得 401。
            .addFilterBefore(new SessionAuthFilter(users), AnonymousAuthenticationFilter.class)
            .addFilterBefore(new ApiTokenAuthFilter(tokens), SessionAuthFilter.class)
            // 前后端分离 + 会话 Cookie。CSRF 在本地阶段关闭以便用 curl 调试；
            // 上公网前应启用并让前端带 XSRF-TOKEN，见方案文档 5.5 档二。
            .csrf(csrf -> csrf.disable())
            .authorizeHttpRequests(auth -> auth
                .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                .requestMatchers("/api/auth/login", "/api/auth/logout").access((authentication, context) ->
                        new AuthorizationDecision(!ApiTokenAuthFilter.isApiToken(authentication.get())))
                .requestMatchers(HttpMethod.GET, "/api/auth/me").authenticated()
                .requestMatchers("/api/public/**").permitAll()
                .requestMatchers("/actuator/health").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/assets/{id}/diff", "/api/assets/{id}/feedbacks",
                        "/api/assets/{id}/security-scan").permitAll()
                .requestMatchers("/api/mcp", "/api/mcp/**").access((authentication, context) -> {
                    if (!ApiTokenAuthFilter.isApiToken(authentication.get())) {
                        throw new InsufficientAuthenticationException("MCP 需要个人访问令牌");
                    }
                    return mcpRead.check(authentication, context);
                })
                .requestMatchers("/api/test-data/**", "/api/admin/**").access(
                        AuthorizationManagers.allOf(sessionOnly, AuthorityAuthorizationManager.hasRole("ADMIN")))
                .requestMatchers(HttpMethod.GET, ASSET_DETAIL_ROUTES).access(assetDetail)
                .requestMatchers(HttpMethod.HEAD, ASSET_DETAIL_ROUTES).access(assetDetail)
                .requestMatchers(HttpMethod.GET, "/api/assets/{id}/export").access(assetRead)
                .requestMatchers(HttpMethod.HEAD, "/api/assets/{id}/export").access(assetRead)
                .requestMatchers(HttpMethod.POST, "/api/assets", "/api/assets/{id}/versions",
                        "/api/assets/{id}/publish", "/api/assets/{id}/files",
                        "/api/assets/{id}/draft/parse-rules", "/api/assets/{id}/draft/scan").access(assetPublish)
                .requestMatchers(HttpMethod.PATCH, "/api/assets/{id}").access(assetPublish)
                .requestMatchers(HttpMethod.PUT, "/api/assets/{id}/draft",
                        "/api/assets/{id}/draft/rule-items").access(assetPublish)
                .requestMatchers(HttpMethod.DELETE, "/api/assets/{id}/files/{fileId}").access(assetPublish)
                .requestMatchers(HttpMethod.GET, PROJECT_READ_ROUTES).access(projectRead)
                .requestMatchers(HttpMethod.HEAD, PROJECT_READ_ROUTES).access(projectRead)
                // projects:read 只授权取用。绑定、解绑和升级沿用项目所有者的会话权限。
                .requestMatchers("/api/**").access(sessionOnly)
                .anyRequest().permitAll()
            )
            // 未登录时返回 401 而非重定向登录页——前端是 SPA，需要状态码。
            .exceptionHandling(e -> e
                .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .formLogin(form -> form.disable())
            .httpBasic(basic -> basic.disable())
            .logout(logout -> logout.disable());

        return http.build();
    }

    private static AuthorizationManager<RequestAuthorizationContext> sessionOrScope(String scope) {
        return (authentication, context) -> {
            var auth = authentication.get();
            if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
                return new AuthorizationDecision(false);
            }
            if (!ApiTokenAuthFilter.isApiToken(auth)) return new AuthorizationDecision(true);
            var authorities = auth.getAuthorities();
            boolean authorized = scope != null && authorities.stream()
                    .anyMatch(authority -> authority.getAuthority().equals("SCOPE_" + scope));
            if (authorized && ASSETS_PUBLISH.equals(scope)) {
                authorized = auth.getPrincipal() instanceof User user && CurrentUser.roleCanPublish(user);
            }
            return new AuthorizationDecision(authorized);
        };
    }
}
