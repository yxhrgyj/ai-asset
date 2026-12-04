package com.company.aiasset.security;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface ApiTokenRepository extends JpaRepository<ApiToken, UUID> {
    List<ApiToken> findByUserIdOrderByCreatedAtDesc(UUID userId);

    @EntityGraph(attributePaths = "user")
    Optional<ApiToken> findByTokenHashAndRevokedAtIsNull(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from ApiToken t where t.id = :id")
    Optional<ApiToken> findByIdForUpdate(@Param("id") UUID id);

    @Modifying
    @Query("""
            update ApiToken t set t.lastUsedAt = :now
            where t.id = :id and t.revokedAt is null
              and (t.expiresAt is null or t.expiresAt > :now)
              and (t.lastUsedAt is null or t.lastUsedAt <= :cutoff)
            """)
    int updateLastUsed(@Param("id") UUID id, @Param("now") Instant now, @Param("cutoff") Instant cutoff);
}
