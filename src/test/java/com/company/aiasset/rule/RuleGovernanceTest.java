package com.company.aiasset.rule;

import com.company.aiasset.PlatformApiTest;
import com.company.aiasset.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Transactional
class RuleGovernanceTest extends PlatformApiTest {
    @Test
    void parsesPreviewsPublishesAndInheritsDraftRulesWithStableContentHash() throws Exception {
        User owner = user(User.Role.AUTHOR);
        User reader = user(User.Role.USER);
        String id = createAsset(owner, "RULE", "governance-" + UUID.randomUUID(), "ORGANIZATION", null, List.of());
        String markdown = """
                # 团队规则

                ## [java.spring.no-field-injection] 禁止字段注入
                <!-- level: REQUIRED; globs: src/main/java/**/*.java, !src/test/**,  -->
                使用构造器注入。

                ```md
                ## [example.code] 这是正文示例
                ```

                ## [java.logging.use-logger] 日志
                使用统一日志。
                """;
        saveBody(id, markdown, owner);
        var preview = session(post("/api/assets/{id}/draft/parse-rules", id), owner)
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].level").value("REQUIRED"))
                .andExpect(jsonPath("$[0].pathGlobs[1]").value("!src/test/**"))
                .andExpect(jsonPath("$[1].level").value("RECOMMENDED")).andReturn();
        List<RuleItemDto> parsed = json.readerForListOf(RuleItemDto.class)
                .readValue(preview.getResponse().getContentAsByteArray());
        assertThat(RuleMarkdownParser.parse(RuleMarkdownParser.render(parsed))).isEqualTo(parsed);
        session(get("/api/assets/{id}/rule-items", id), owner).andExpect(content().json("[]"));
        session(post("/api/assets/{id}/draft/parse-rules?apply=true", id), owner)
                .andExpect(content().json(json.writeValueAsString(parsed), true));

        var first = publish(id, owner);
        String firstHash = first.get("contentHash").asText();
        UUID firstVersion = UUID.fromString(first.get("id").asText());
        assertThat(firstHash).matches("[0-9a-f]{64}");
        session(put("/api/assets/{id}/draft/rule-items", id), owner, List.of())
                .andExpect(status().isConflict());

        newDraft(id, owner);
        session(get("/api/assets/{id}/rule-items", id), owner)
                .andExpect(content().json(json.writeValueAsString(parsed), true));
        session(get("/api/assets/{id}/rule-items?versionNo=2", id), reader).andExpect(status().isNotFound());
        session(get("/api/assets/{id}/rule-items", id), reader)
                .andExpect(content().json(json.writeValueAsString(parsed), true));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM rule_items r JOIN asset_versions v ON v.id = r.asset_version_id
                WHERE v.asset_id = ? AND v.version_no IN (1, 2)
                """, Long.class, UUID.fromString(id))).isEqualTo(4);
        assertThat(publish(id, owner).get("contentHash").asText()).isEqualTo(firstHash);

        newDraft(id, owner);
        var changed = new RuleItemDto(parsed.getFirst().ruleKey(), parsed.getFirst().title(), parsed.getFirst().body(),
                parsed.getFirst().level(), List.of("src/main/java/**"), parsed.getFirst().sortOrder());
        session(put("/api/assets/{id}/draft/rule-items", id), owner, List.of(changed, parsed.getLast()))
                .andExpect(status().isOk());
        assertThat(publish(id, owner).get("contentHash").asText()).isNotEqualTo(firstHash);
        session(get("/api/assets/{id}/rule-items?versionNo=1", id), owner)
                .andExpect(content().json(json.writeValueAsString(parsed), true));
        databaseRejects("UPDATE rule_items SET body = '不可写' WHERE asset_version_id = ?",
                "正式版本不可变", firstVersion);
        databaseRejects("DELETE FROM rule_items WHERE asset_version_id = ?", "正式版本不可变", firstVersion);
        databaseRejects("""
                INSERT INTO rule_items (asset_version_id, rule_key, title, body, level)
                VALUES (?, 'guard.insert', 'title', 'body', 'REQUIRED')
                """, "正式版本不可变", firstVersion);
        databaseRejects("UPDATE asset_versions SET body = '不可写' WHERE id = ?", "正式版本不可变", firstVersion);
    }

    @Test
    void replacesRulesAtomicallyAndPublishesStructuredRulesWithoutMarkdown() throws Exception {
        User owner = user(User.Role.AUTHOR);
        User other = user(User.Role.AUTHOR);
        User admin = user(User.Role.ADMIN);
        String id = createAsset(owner, "RULE", "structured-" + UUID.randomUUID(), "PROJECT", null, List.of());
        var rule = Map.of("ruleKey", "java.valid", "title", "标题", "body", "正文", "level", "REQUIRED",
                "pathGlobs", List.of("  src/** ", " ", "!test/**"));
        String route = "/api/assets/{id}/draft/rule-items";
        session(put(route, id), other, List.of(rule)).andExpect(status().isForbidden());
        session(put(route, id), admin, List.of(rule))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].sortOrder").value(0))
                .andExpect(jsonPath("$[0].pathGlobs").value(contains("src/**", "!test/**")));
        session(put(route, id), owner, List.of(rule, rule)).andExpect(status().isBadRequest());
        session(put(route, id), owner, List.of(Map.of("ruleKey", "BAD", "title", "标题", "body", "正文", "level", "REQUIRED")))
                .andExpect(status().isBadRequest());
        session(put(route, id), owner, List.of(Map.of("ruleKey", "x.good", "title", " ", "body", "正文", "level", "RECOMMENDED")))
                .andExpect(status().isBadRequest());
        session(put(route, id), owner, List.of(Map.of("ruleKey", "x.good", "title", "标题", "body", "正文", "level", "UNKNOWN")))
                .andExpect(status().isBadRequest());
        session(post("/api/assets/{id}/draft/parse-rules?apply=true", id), owner).andExpect(status().isBadRequest());
        session(get("/api/assets/{id}/rule-items", id), owner)
                .andExpect(jsonPath("$[0].ruleKey").value("java.valid"));
        assertThat(publish(id, owner).get("contentHash").asText()).matches("[0-9a-f]{64}");

        String nonRuleId = createAsset(owner, "SKILL", "skill-" + UUID.randomUUID(), "ORGANIZATION", null, List.of());
        session(put(route, nonRuleId), owner, List.of(rule)).andExpect(status().isBadRequest());
    }

    @Test
    void recordsAssetActionsOnceAndEnforcesAppendOnlyAudit() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String id = createAsset(owner, "DOCUMENT", "audit-" + UUID.randomUUID(), "ORGANIZATION", null, List.of());
        saveBody(id, "审计版本", owner);
        var version = publish(id, owner);
        session(post("/api/assets/{id}/archive", id), owner).andExpect(status().isNoContent());
        session(post("/api/assets/{id}/archive", id), owner).andExpect(status().isNoContent());
        assertThat(jdbc.queryForList("""
                SELECT action FROM audit_logs WHERE target_type = 'ASSET' AND target_id = ? AND actor_user_id = ?
                ORDER BY id
                """, String.class, id, owner.getId()))
                .containsExactly("ASSET_CREATE", "ASSET_PUBLISH", "ASSET_ARCHIVE");
        assertThat(jdbc.queryForObject("""
                SELECT detail->>'contentHash' FROM audit_logs WHERE target_id = ? AND action = 'ASSET_PUBLISH'
                """, String.class, id)).isEqualTo(version.get("contentHash").asText());
        databaseRejects("UPDATE audit_logs SET action = '修改' WHERE target_id = ?", "审计日志只允许追加", id);
        databaseRejects("DELETE FROM audit_logs WHERE target_id = ?", "审计日志只允许追加", id);
    }
}
