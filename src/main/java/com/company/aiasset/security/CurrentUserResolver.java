package com.company.aiasset.security;

import com.company.aiasset.user.User;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.util.stream.Collectors;

@Component
public class CurrentUserResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return CurrentUser.class.equals(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(MethodParameter parameter,
                                  ModelAndViewContainer mav,
                                  NativeWebRequest webRequest,
                                  WebDataBinderFactory binderFactory) {

        var current = fromAuthentication(SecurityContextHolder.getContext().getAuthentication());
        if (current == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return current;
    }

    public static CurrentUser fromAuthentication(org.springframework.security.core.Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof User user)) {
            // 正常情况下 SecurityConfig 已拦住未登录请求，
            // 走到这里说明某个端点漏配了鉴权规则——按未授权处理而非返回 null。
            return null;
        }
        var tokenId = ApiTokenAuthFilter.tokenId(auth);
        if (tokenId == null) return new CurrentUser(user);
        var scopes = auth.getAuthorities().stream().map(authority -> authority.getAuthority())
                .filter(value -> value.startsWith("SCOPE_")).map(value -> value.substring("SCOPE_".length()))
                .collect(Collectors.toUnmodifiableSet());
        return new CurrentUser(user, tokenId, scopes);
    }
}
