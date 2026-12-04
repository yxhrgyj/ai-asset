package com.company.aiasset.security;

import com.company.aiasset.asset.AssetService;
import com.company.aiasset.audit.AuditLogService;
import com.company.aiasset.user.User;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class ApiTokenService {
    static final String ASSETS_READ = "assets:read";
    static final String ASSETS_PUBLISH = "assets:publish";
    static final String PROJECTS_READ = "projects:read";
    static final String MCP_READ = "mcp:read";

    private static final List<String> DEFAULT_SCOPES = List.of(ASSETS_READ, PROJECTS_READ, MCP_READ);
    private static final Set<String> VALID_SCOPES = Set.of(ASSETS_READ, ASSETS_PUBLISH, PROJECTS_READ, MCP_READ);
    private static final Set<Integer> VALID_DAYS = Set.of(30, 90, 365);
    private static final Pattern FORMAT = Pattern.compile("aia_[A-Za-z0-9_-]{43}");
    private static final Duration USE_INTERVAL = Duration.ofMinutes(5);
    private final SecureRandom random = new SecureRandom();
    private final ApiTokenRepository tokens;
    private final AuditLogService audit;

    public ApiTokenService(ApiTokenRepository tokens, AuditLogService audit) {
        this.tokens = tokens;
        this.audit = audit;
    }

    public record TokenView(UUID id, String name, String tokenPrefix, List<String> scopes, Instant expiresAt,
                            Instant lastUsedAt, Instant revokedAt, Instant createdAt, Status status,
                            @JsonInclude(JsonInclude.Include.NON_NULL) String plainTextToken) {}

    public enum Status { ACTIVE, EXPIRED, REVOKED }

    record ValidToken(UUID id, User user, List<String> scopes) {}

    @Transactional(readOnly = true)
    public List<TokenView> list(User user) {
        Instant now = Instant.now();
        return tokens.findByUserIdOrderByCreatedAtDesc(user.getId()).stream()
                .map(token -> view(token, now, null)).toList();
    }

    @Transactional
    public TokenView create(User user, String name, List<String> requestedScopes, Integer expiresInDays) {
        if (name == null || name.isBlank()) throw bad("令牌名称不能为空");
        List<String> scopes = requestedScopes == null ? DEFAULT_SCOPES : requestedScopes;
        if (scopes.isEmpty() || scopes.stream().anyMatch(scope -> scope == null || !VALID_SCOPES.contains(scope))) {
            throw bad("令牌权限范围不能为空或包含未知权限");
        }
        if (expiresInDays != null && !VALID_DAYS.contains(expiresInDays)) {
            throw bad("有效期可选 30、90、365 天或 null（永不过期）");
        }
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        String plain = "aia_" + Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        Instant now = Instant.now();
        Instant expiresAt = expiresInDays == null ? null : now.plus(Duration.ofDays(expiresInDays));
        ApiToken token = tokens.save(new ApiToken(user, name.strip(), plain.substring(0, 12),
                AssetService.sha256(plain), scopes.stream().distinct().toList(), expiresAt, now));
        audit.append(user.getId(), "TOKEN_CREATE", "API_TOKEN", token.id(), Map.of("scopes", token.scopes()));
        return view(token, now, plain);
    }

    @Transactional
    public void revoke(UUID id, User actor) {
        ApiToken token = tokens.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "令牌不存在"));
        if (!actor.getId().equals(token.user().getId()) && actor.getRole() != User.Role.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅令牌本人或管理员可以吊销");
        }
        if (token.revokedAt() != null) return;
        token.revoke(Instant.now());
        audit.append(actor.getId(), "TOKEN_REVOKE", "API_TOKEN", id, Map.of("userId", token.user().getId()));
    }

    @Transactional
    Optional<ValidToken> authenticate(String plain) {
        if (!FORMAT.matcher(plain).matches()) return Optional.empty();
        Instant now = Instant.now();
        return tokens.findByTokenHashAndRevokedAtIsNull(AssetService.sha256(plain))
                .filter(token -> !token.expiredAt(now) && token.user().getStatus() == User.Status.ACTIVE)
                .map(token -> {
                    Instant cutoff = now.minus(USE_INTERVAL);
                    if (token.lastUsedAt() == null || !token.lastUsedAt().isAfter(cutoff)) {
                        tokens.updateLastUsed(token.id(), now, cutoff);
                    }
                    return new ValidToken(token.id(), token.user(), token.scopes());
                });
    }

    private static TokenView view(ApiToken token, Instant now, String plain) {
        Status status = token.revokedAt() != null ? Status.REVOKED
                : token.expiredAt(now) ? Status.EXPIRED : Status.ACTIVE;
        return new TokenView(token.id(), token.name(), token.prefix(), token.scopes(), token.expiresAt(),
                token.lastUsedAt(), token.revokedAt(), token.createdAt(), status, plain);
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
