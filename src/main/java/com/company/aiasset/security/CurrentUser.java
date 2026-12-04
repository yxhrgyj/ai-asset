package com.company.aiasset.security;

import com.company.aiasset.user.User;

import java.util.Set;
import java.util.UUID;

/**
 * 控制器方法参数，由 CurrentUserResolver 注入。
 * 用类型而非 @AuthenticationPrincipal 是为了让签名自解释。
 */
public record CurrentUser(User user, UUID tokenId, Set<String> scopes) {
    public CurrentUser(User user) {
        this(user, null, Set.of());
    }

    public boolean apiToken() { return tokenId != null; }

    public boolean hasRole(User.Role role) {
        return user.getRole() == role;
    }

    public boolean canAuthor() {
        if (!apiToken()) return user.getRole() != User.Role.USER;
        return scopes.contains(ApiTokenService.ASSETS_PUBLISH) && roleCanPublish(user);
    }

    public boolean canReadPublishedAssets() {
        return !apiToken() || scopes.contains(ApiTokenService.ASSETS_READ);
    }

    static boolean roleCanPublish(User user) {
        return user.getRole() == User.Role.AUTHOR || user.getRole() == User.Role.ADMIN;
    }
}
