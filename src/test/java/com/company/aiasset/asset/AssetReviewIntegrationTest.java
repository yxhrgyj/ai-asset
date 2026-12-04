package com.company.aiasset.asset;

import com.company.aiasset.PlatformApiTest;
import com.company.aiasset.user.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Transactional
class AssetReviewIntegrationTest extends PlatformApiTest {
    @PersistenceContext
    private EntityManager entityManager;

    @Test
    void credentialScanAllowsReferencesAndBlocksTokenFormatsAndComplexLiterals() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String id = asset(owner, "MCP_CONFIG");
        saveBody(id, """
                api_key=process.env.ASSET_TOKEN_2026
                secret: process.env["ASSET_TOKEN_2026"]
                token = os.environ.get("ASSET_TOKEN_2026")
                password = System.getenv("ASSET_TOKEN_2026")
                token = "${ASSET_TOKEN_2026}"
                token = "prefix_REPLACE_ME_2026"
                api_key = "<INSERT_YOUR_API_KEY_2026>"
                password: string
                password: number
                password: boolean
                secret: text
                token: uuid
                password=Simple9
                password=long_regular_lowercase_words
                """, owner);
        session(post("/api/assets/{id}/draft/scan", id), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.findings").isEmpty());

        saveBody(id, String.join("\n",
                "AKIA" + "0".repeat(16),
                "eyJ" + "aaaa.bbbb.cccc",
                "sk-" + "a".repeat(20),
                "aia_" + "a".repeat(43),
                "{\"api_key\": \"Ab4v-29m_R8s9Qkp\"}"), owner);
        session(post("/api/assets/{id}/publish", id), owner).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.findings.length()").value(5));
    }

    @Test
    void blockedPublishKeepsDraftAndWritesAuditThenWarnAllowsRelease() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String id = asset(owner, "DOCUMENT");
        saveBody(id, "Fixture\n-----BEGIN " + "PRIVATE KEY-----", owner);
        session(post("/api/assets/{id}/draft/scan", id), owner)
                .andExpect(status().isOk()).andExpect(jsonPath("$.findings[0].line").value(2));
        session(post("/api/assets/{id}/publish", id), owner).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.result").value("BLOCK"));
        assertThat(jdbc.queryForObject("SELECT status FROM asset_versions WHERE asset_id=?", String.class,
                UUID.fromString(id))).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE action='SECURITY_SCAN_BLOCK' AND actor_user_id IS NOT NULL", Long.class))
                .isPositive();
        saveBody(id, "参考 https://example.com/guide", owner);
        publish(id, owner);
        mvc.perform(get("/api/assets/{id}/security-scan?versionNo=1", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("WARN"));
    }

    @Test
    void publishesDiffAndTracksIdempotentVotesAndReports() throws Exception {
        User owner = user(User.Role.AUTHOR);
        User visitor = user(User.Role.USER);
        String id = asset(owner, "RULE");
        saveBody(id, "First body", owner);
        jdbc.update("""
                INSERT INTO asset_files (asset_version_id, relative_path, mime_type, size_bytes, content_hash, text_content)
                SELECT id, 'notes.txt', 'text/plain', 5, 'first-hash', 'First' FROM asset_versions WHERE asset_id=?
                """, UUID.fromString(id));
        var rule = Map.of("ruleKey", "test.rule", "title", "标题", "body", "First rule", "level", "REQUIRED", "sortOrder", 0);
        session(put("/api/assets/{id}/draft/rule-items", id), owner, List.of(rule)).andExpect(status().isOk());
        String project = createProject(owner, "review-project-" + UUID.randomUUID(), List.of());
        var firstVersion = publish(id, owner);
        session(post("/api/projects/{id}/rules", project), owner,
                Map.of("assetVersionId", firstVersion.get("id").asText())).andExpect(status().isCreated());
        newDraft(id, owner);
        saveBody(id, "Second body", owner);
        entityManager.flush();
        assertThat(jdbc.update("""
                UPDATE asset_files SET size_bytes=6, content_hash='second-hash', text_content='Second'
                WHERE asset_version_id=(SELECT id FROM asset_versions WHERE asset_id=? AND status='DRAFT')
                """, UUID.fromString(id))).isEqualTo(1);
        entityManager.clear();
        session(put("/api/assets/{id}/draft/rule-items", id), owner, List.of()).andExpect(status().isOk());
        mvc.perform(get("/api/assets/{id}/diff?fromVersion=1&toVersion=2", id)).andExpect(status().isNotFound());
        publish(id, owner);
        mvc.perform(get("/api/assets/{id}/diff?fromVersion=1&toVersion=2", id))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fromBody").value("First body"))
                .andExpect(jsonPath("$.toBody").value("Second body"))
                .andExpect(jsonPath("$.files[0].key").value("notes.txt"))
                .andExpect(jsonPath("$.files[0].change").value("MODIFIED"))
                .andExpect(jsonPath("$.ruleItems[0].change").value("REMOVED"));
        for (int i=0; i<2; i++) {
            session(post("/api/assets/{id}/upvote", id), visitor, Map.of("upvoted", true))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.upvotes").value(1));
        }
        session(post("/api/assets/{id}/feedbacks", id), visitor,
                Map.of("kind", "OUTDATED_REPORT", "versionNo", 1, "content", "版本示例需要更新"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").isString());
        String feedback = body(mvc.perform(get("/api/assets/{id}/feedbacks", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].versionNo").value(1)).andReturn()).at("/items/0/id").asText();
        session(post("/api/assets/{id}/feedbacks/{feedbackId}/resolve", id, feedback), visitor).andExpect(status().isForbidden());
        session(get("/api/statistics/governance"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.pendingCount").value(1)).andExpect(jsonPath("$.channels.length()").value(3))
                .andExpect(jsonPath("$.projects.outdatedProjects").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));
        session(post("/api/assets/{id}/feedbacks/{feedbackId}/resolve", id, feedback), owner).andExpect(status().isNoContent());
        session(get("/api/statistics/governance"), owner).andExpect(jsonPath("$.pendingCount").value(0));
    }

    private String asset(User owner, String type) throws Exception {
        return createAsset(owner, type, "review-" + UUID.randomUUID(), "ORGANIZATION", null, List.of());
    }
}
