package com.company.aiasset.security;

import com.company.aiasset.user.User;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "api_tokens")
public class ApiToken {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", updatable = false)
    private User user;

    @Column(nullable = false, updatable = false)
    private String name;

    @Column(name = "token_prefix", nullable = false, updatable = false)
    private String tokenPrefix;

    @Column(name = "token_hash", nullable = false, updatable = false)
    private String tokenHash;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, updatable = false, columnDefinition = "text[]")
    private String[] scopes;

    @Column(name = "expires_at", updatable = false)
    private Instant expiresAt;

    @Column(name = "last_used_at", insertable = false, updatable = false)
    private Instant lastUsedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ApiToken() {}

    ApiToken(User user, String name, String prefix, String hash, List<String> scopes,
             Instant expiresAt, Instant createdAt) {
        this.user = user;
        this.name = name;
        this.tokenPrefix = prefix;
        this.tokenHash = hash;
        this.scopes = scopes.toArray(String[]::new);
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
    }

    UUID id() { return id; }
    User user() { return user; }
    String name() { return name; }
    String prefix() { return tokenPrefix; }
    List<String> scopes() { return List.of(scopes); }
    Instant expiresAt() { return expiresAt; }
    Instant lastUsedAt() { return lastUsedAt; }
    Instant revokedAt() { return revokedAt; }
    Instant createdAt() { return createdAt; }

    boolean expiredAt(Instant time) {
        return expiresAt != null && !expiresAt.isAfter(time);
    }

    void revoke(Instant time) {
        revokedAt = time;
    }
}
