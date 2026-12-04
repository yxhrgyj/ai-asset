package com.company.aiasset.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;

/** 由 SecurityConfig 注册，在还原 Session 会话前先检查显式 Bearer PAT。 */
public class ApiTokenAuthFilter extends OncePerRequestFilter {
    private static final String BEARER = "Bearer ";
    private final ApiTokenService tokens;

    public ApiTokenAuthFilter(ApiTokenService tokens) {
        this.tokens = tokens;
    }

    record TokenDetails(UUID tokenId) {}

    static boolean isApiToken(Authentication authentication) {
        return tokenId(authentication) != null;
    }

    static UUID tokenId(Authentication authentication) {
        return authentication != null && authentication.getDetails() instanceof TokenDetails details
                ? details.tokenId() : null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())
                || !header.startsWith("aia_", BEARER.length())) {
            chain.doFilter(request, response);
            return;
        }

        var found = tokens.authenticate(header.substring(BEARER.length()));
        if (found.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write("{\"message\":\"个人访问令牌无效或已失效\"}");
            return;
        }

        ApiTokenService.ValidToken token = found.get();
        var authorities = new ArrayList<SimpleGrantedAuthority>();
        authorities.add(new SimpleGrantedAuthority("ROLE_" + token.user().getRole().name()));
        token.scopes().forEach(scope -> authorities.add(new SimpleGrantedAuthority("SCOPE_" + scope)));
        var authentication = UsernamePasswordAuthenticationToken.authenticated(token.user(), null, authorities);
        authentication.setDetails(new TokenDetails(token.id()));
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        chain.doFilter(request, response);
    }
}
