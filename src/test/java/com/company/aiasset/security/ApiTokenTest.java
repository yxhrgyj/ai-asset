package com.company.aiasset.security;

import com.company.aiasset.PlatformApiTest;
import com.company.aiasset.asset.AssetService;
import com.company.aiasset.user.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Transactional
class ApiTokenTest extends PlatformApiTest {
    @Autowired EntityManager entities;

    @Test
    void returnsPlainTokenOnceAndStoresOnlyItsPrefixHashAndAudit() throws Exception {
        User owner = user(User.Role.AUTHOR);
        User another = user(User.Role.USER);
        var response = session(post("/api/tokens"), owner, Map.of("name", "My TRAE token", "expiresInDays", 30))
                .andExpect(status().isCreated()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.scopes").value(contains("assets:read", "projects:read", "mcp:read")))
                .andExpect(jsonPath("$.status").value("ACTIVE")).andReturn();
        var created = body(response);
        String plain = created.get("plainTextToken").asText();
        assertThat(plain.matches("aia_[A-Za-z0-9_-]{43}")).isTrue();
        UUID id = UUID.fromString(created.get("id").asText());
        var record = jdbc.queryForMap("SELECT token_prefix, token_hash, expires_at FROM api_tokens WHERE id = ?", id);
        assertThat(record.get("token_prefix")).isEqualTo(plain.substring(0, 12));
        assertThat(record.get("token_hash")).isEqualTo(AssetService.sha256(plain));
        assertThat(OffsetDateTime.parse(created.get("expiresAt").asText())).isBetween(
                OffsetDateTime.now().plusDays(29), OffsetDateTime.now().plusDays(31));

        session(get("/api/tokens"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id.toString()))
                .andExpect(jsonPath("$[0].plainTextToken").doesNotHaveJsonPath())
                .andExpect(jsonPath("$[0].tokenHash").doesNotHaveJsonPath());
        session(get("/api/tokens"), another).andExpect(content().json("[]"));
        bearer(get("/api/tokens"), plain).andExpect(status().isForbidden());
        bearer(post("/api/tokens"), plain).andExpect(status().isForbidden());
        bearer(delete("/api/tokens/{id}", id), plain).andExpect(status().isForbidden());
        session(post("/api/tokens"), owner, Map.of("name", "Empty", "scopes", List.of()))
                .andExpect(status().isBadRequest());
        session(post("/api/tokens"), owner, Map.of("name", "Unknown", "scopes", List.of("admin:all")))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForList("SELECT action FROM audit_logs WHERE target_id = ?", String.class, id.toString()))
                .containsExactly("TOKEN_CREATE");
    }

    @Test
    void authorizesPublishedReadsAndRequiresScopeAndRoleForWrites() throws Exception {
        User owner = user(User.Role.AUTHOR);
        User viewer = user(User.Role.USER);
        String project = createProject(owner, "private-" + UUID.randomUUID(), List.of());
        String read = token(owner, "assets:read");
        String projectRead = token(owner, "projects:read");
        String external = token(viewer, "projects:read");
        String publishAsViewer = token(viewer, "assets:publish");
        String publishAsApprover = token(user(User.Role.APPROVER), "assets:publish");
        String publishAsOwner = token(owner, "assets:publish");
        String tag = "pat-test-" + UUID.randomUUID();
        String asset = createAsset(owner, "RULE", tag, "PROJECT", null, List.of(tag));
        var item = Map.of("ruleKey", "java.pat-rule", "title", "Rule", "body", "Body", "level", "REQUIRED");
        bearer(get("/api/assets/{id}", asset), read).andExpect(status().isNotFound());
        bearer(get("/api/assets").param("tag", tag), read).andExpect(jsonPath("$.total").value(0));
        bearer(put("/api/assets/{id}/draft/rule-items", asset), read, List.of(item)).andExpect(status().isForbidden());
        bearer(put("/api/assets/{id}/draft/rule-items", asset), publishAsViewer, List.of(item))
                .andExpect(status().isForbidden());
        var draft = Map.of("name", "PAT created rule", "slug", tag + "-new", "type", "RULE");
        bearer(post("/api/assets"), publishAsApprover, draft).andExpect(status().isForbidden());
        bearer(post("/api/assets"), publishAsOwner, draft).andExpect(status().isCreated());
        bearer(put("/api/assets/{id}/draft/rule-items", asset), publishAsOwner, List.of(item))
                .andExpect(status().isOk());
        bearer(post("/api/assets/{id}/publish", asset), publishAsOwner).andExpect(status().isOk());
        newDraft(asset, owner);
        bearer(get("/api/assets/{id}", asset), read).andExpect(status().isOk())
                .andExpect(jsonPath("$.currentVersion.versionNo").value(1))
                .andExpect(jsonPath("$.versions.length()").value(1))
                .andExpect(jsonPath("$.canEdit").value(false));
        bearer(get("/api/assets/{id}/rule-items", asset), read).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].ruleKey").value("java.pat-rule"));
        bearer(get("/api/assets/{id}/rule-items?versionNo=2", asset), read).andExpect(status().isNotFound());
        bearer(get("/api/assets/{id}/export?versionNo=2", asset), read).andExpect(status().isNotFound());
        bearer(get("/api/assets").param("tag", tag), read).andExpect(jsonPath("$.total").value(1));
        bearer(get("/api/assets/{id}", asset), publishAsOwner).andExpect(status().isForbidden());
        bearer(get("/api/projects/{id}/manifest", project), read).andExpect(status().isForbidden());
        bearer(get("/api/projects/{id}/manifest", project), projectRead).andExpect(status().isOk());
        bearer(get("/api/projects/{id}/manifest", project), external).andExpect(status().isForbidden());
        bearer(post("/api/projects/{id}/assets", project), projectRead, Map.of("assetVersionId", UUID.randomUUID()))
                .andExpect(status().isForbidden());

        session(post("/api/assets/{id}/archive", asset), owner).andExpect(status().isNoContent());
        bearer(get("/api/assets/{id}", asset), read).andExpect(status().isNotFound());
        bearer(get("/api/assets").param("archived", "true").param("tag", tag), read)
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void validatesExpiryDisableAndRevocationOnEveryRequestAndThrottlesLastUsed() throws Exception {
        User owner = user(User.Role.AUTHOR);
        User outsider = user(User.Role.USER);
        User admin = user(User.Role.ADMIN);
        var created = body(session(post("/api/tokens"), owner, Map.of("name", "Lifecycle"))
                .andExpect(status().isCreated()).andReturn());
        UUID id = UUID.fromString(created.get("id").asText());
        String plain = created.get("plainTextToken").asText();

        bearer(get("/api/auth/me"), plain).andExpect(status().isOk());
        OffsetDateTime firstUse = lastUse(id);
        assertThat(firstUse).isNotNull();
        bearer(get("/api/auth/me"), plain).andExpect(status().isOk());
        assertThat(lastUse(id)).isEqualTo(firstUse);
        jdbc.update("UPDATE api_tokens SET last_used_at = now() - interval '6 minutes' WHERE id = ?", id);
        entities.clear();
        bearer(get("/api/auth/me"), plain).andExpect(status().isOk());
        assertThat(lastUse(id)).isAfter(firstUse);

        jdbc.update("UPDATE api_tokens SET expires_at = clock_timestamp() - interval '1 second' WHERE id = ?", id);
        entities.clear();
        bearer(get("/api/auth/me"), plain).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").isNotEmpty());
        session(get("/api/tokens"), owner).andExpect(jsonPath("$[0].status").value("EXPIRED"));
        jdbc.update("UPDATE api_tokens SET expires_at = NULL WHERE id = ?", id);
        jdbc.update("UPDATE users SET status = 'DISABLED' WHERE id = ?", owner.getId());
        entities.clear();
        bearer(get("/api/auth/me"), plain).andExpect(status().isUnauthorized());
        jdbc.update("UPDATE users SET status = 'ACTIVE' WHERE id = ?", owner.getId());
        entities.clear();

        session(delete("/api/tokens/{id}", id), outsider).andExpect(status().isForbidden());
        bearer(get("/api/auth/me"), plain).andExpect(status().isOk());
        session(delete("/api/tokens/{id}", id), admin).andExpect(status().isNoContent());
        session(delete("/api/tokens/{id}", id), owner).andExpect(status().isNoContent());
        bearer(get("/api/auth/me"), plain).andExpect(status().isUnauthorized());
        session(get("/api/tokens"), owner).andExpect(jsonPath("$[0].status").value("REVOKED"));
        assertThat(jdbc.queryForList("SELECT action FROM audit_logs WHERE target_id = ? ORDER BY id",
                String.class, id.toString())).containsExactly("TOKEN_CREATE", "TOKEN_REVOKE");
        assertThat(jdbc.queryForObject("SELECT actor_user_id FROM audit_logs WHERE target_id = ? AND action = 'TOKEN_REVOKE'",
                UUID.class, id.toString())).isEqualTo(admin.getId());
    }

    @Test
    void bearerTakesPrecedenceWithoutOverwritingOrFallingBackToBrowserSession() throws Exception {
        String password = UUID.randomUUID().toString();
        String username = "browser-" + UUID.randomUUID();
        User browser = users.saveAndFlush(new User(username, username, passwordEncoder.encode(password), User.Role.ADMIN));
        User automation = user(User.Role.USER);
        entities.clear();
        var login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("username", browser.getUsername(), "password", password))))
                .andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) login.getRequest().getSession(false);
        String plain = token(automation, "assets:read");

        var tokenRequest = bearer(get("/api/auth/me"), plain).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(automation.getId().toString())).andReturn();
        assertThat(tokenRequest.getRequest().getSession(false)).isNull();
        bearer(get("/api/auth/me").session(session), plain).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(automation.getId().toString()));
        bearer(get("/api/admin/storage").session(session), plain).andExpect(status().isForbidden());
        bearer(post("/api/auth/logout").session(session), plain).andExpect(status().isForbidden());
        bearer(get("/api/auth/me").session(session), "aia_invalid").andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(browser.getId().toString()));
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
    }

    private String token(User owner, String scope) throws Exception {
        return body(session(post("/api/tokens"), owner, Map.of("name", scope, "scopes", List.of(scope)))
                .andExpect(status().isCreated()).andReturn()).get("plainTextToken").asText();
    }

    private ResultActions bearer(MockHttpServletRequestBuilder request, String token) throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private ResultActions bearer(MockHttpServletRequestBuilder request, String token, Object body) throws Exception {
        return bearer(request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)), token);
    }

    private OffsetDateTime lastUse(UUID id) {
        return jdbc.queryForObject("SELECT last_used_at FROM api_tokens WHERE id = ?", OffsetDateTime.class, id);
    }
}
