package com.company.aiasset.project;

import com.company.aiasset.PlatformApiTest;
import com.company.aiasset.user.User;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Transactional
class ProjectBundleTest extends PlatformApiTest {
    @Test
    void matchesTechStackThenLegacyTagsAndTracesStableLayerOverrides() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String prefix = "merge" + UUID.randomUUID().toString().replace("-", "");
        String project = createProject(owner, prefix, List.of("JaVa"));
        String orgZ = rule(owner, prefix + "-z", "ORGANIZATION", null, List.of(),
                List.of(item(prefix + ".same", "组织规则 Z", "REQUIRED")));
        rule(owner, prefix + "-a", "ORGANIZATION", null, List.of(),
                List.of(item(prefix + ".shared", "组织规则", "REQUIRED"),
                        item(prefix + ".same", "组织规则 A", "REQUIRED")));
        String tech = rule(owner, prefix + "-tech", "TECH_STACK", "JAVA", List.of(),
                List.of(item(prefix + ".shared", "技术栈规则", "REQUIRED")));
        String legacy = rule(owner, prefix + "-legacy", "TECH_STACK", "older-value", List.of("jAvA"),
                List.of(item(prefix + ".legacy", "历史标签", "RECOMMENDED")));
        rule(owner, prefix + "-unmatched", "TECH_STACK", "python", List.of("python"),
                List.of(item(prefix + ".unmatched", "不匹配", "REQUIRED")));
        String local = rule(owner, prefix + "-project", "PROJECT", null, List.of(),
                List.of(item(prefix + ".shared", "项目覆盖", "REQUIRED")));
        bindVersion(project, "rules", versionId(local), owner);

        var response = session(get("/api/projects/{id}/merged-rules", project), owner)
                .andExpect(status().isOk()).andReturn();
        List<JsonNode> scoped = new ArrayList<>();
        body(response).get("rules").forEach(node -> {
            if (node.get("ruleKey").asText().startsWith(prefix)) scoped.add(node);
        });
        assertThat(scoped).extracting(node -> node.get("ruleKey").asText())
                .containsExactly(prefix + ".same", prefix + ".shared", prefix + ".legacy");
        assertThat(scoped.get(0).get("sourceAssetId").asText()).isEqualTo(orgZ);
        assertThat(scoped.get(1).get("sourceAssetId").asText()).isEqualTo(local);
        assertThat(scoped.get(1).get("sourceAssetSlug").asText()).isEqualTo(prefix + "-project");
        assertThat(scoped.get(1).get("sourceAssetName").asText()).isEqualTo(prefix + "-project");
        assertThat(scoped.get(1).get("sourceScope").asText()).isEqualTo("PROJECT");
        assertThat(scoped.get(1).get("sourceVersionNo").asInt()).isEqualTo(1);
        assertThat(scoped.get(1).get("overriddenScopes").toString()).isEqualTo("[\"ORGANIZATION\",\"TECH_STACK\"]");
        assertThat(scoped.get(2).get("sourceAssetId").asText()).isEqualTo(legacy);

        session(delete("/api/projects/{id}/rules/{versionId}", project, versionId(local)), owner)
                .andExpect(status().isNoContent());
        session(get("/api/projects/{id}/merged-rules", project), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.rules[?(@.ruleKey == '" + prefix + ".shared')].sourceAssetId")
                        .value(contains(tech)));
    }

    @Test
    void bindsListsUpgradesAndUnbindsProjectAssetsAndRulesWithManifestAndAudit() throws Exception {
        User owner = user(User.Role.AUTHOR);
        User stranger = user(User.Role.USER);
        String slug = "suite-" + UUID.randomUUID();
        String project = createProject(owner, slug, List.of("vue3"));
        String skill = createAsset(owner, "SKILL", slug + "-skill", "ORGANIZATION", null, List.of());
        saveBody(skill, "First skill", owner);
        var firstSkill = publish(skill, owner);
        bindVersion(project, "assets", firstSkill.get("id").asText(), owner)
                .andExpect(jsonPath("$.asset.compatibleTools[0]").value("trae"))
                .andExpect(jsonPath("$.outdated").value(false));
        String config = createAsset(owner, "MCP_CONFIG", slug + "-config", "ORGANIZATION", null, List.of());
        saveBody(config, "{\"mcpServers\":{}}", owner);
        var firstConfig = publish(config, owner);
        bindVersion(project, "assets", firstConfig.get("id").asText(), owner)
                .andExpect(jsonPath("$.asset.type").value("MCP_CONFIG"));
        String doc = createAsset(owner, "DOCUMENT", slug + "-document", "ORGANIZATION", null, List.of());
        saveBody(doc, "Instruction manual", owner);
        var firstDoc = publish(doc, owner);
        bindVersion(project, "assets", firstDoc.get("id").asText(), owner)
                .andExpect(jsonPath("$.asset.type").value("DOCUMENT"));

        newDraft(skill, owner);
        saveBody(skill, "Updated skill", owner);
        var secondSkill = publish(skill, owner);
        newDraft(skill, owner);
        String rule = rule(owner, slug + "-rule", "PROJECT", null, List.of(),
                List.of(item("suite.only-project", "First rule", "REQUIRED")));
        String firstRuleVersion = versionId(rule);
        bindVersion(project, "rules", firstRuleVersion, owner);
        newDraft(rule, owner);
        session(put("/api/assets/{id}/draft/rule-items", rule), owner,
                List.of(item("suite.only-project", "Updated rule", "REQUIRED"))).andExpect(status().isOk());
        var secondRule = publish(rule, owner);

        session(get("/api/projects/{id}/manifest", project), stranger).andExpect(status().isForbidden());
        session(put("/api/projects/{id}/assets/{assetId}/upgrade", project, skill), stranger)
                .andExpect(status().isForbidden());
        session(get("/api/projects/{id}/assets", project), owner)
                .andExpect(jsonPath("$[?(@.assetId == '" + skill + "')].versionNo").value(contains(1)))
                .andExpect(jsonPath("$[?(@.assetId == '" + skill + "')].latestVersionNo").value(contains(2)))
                .andExpect(jsonPath("$[?(@.assetId == '" + skill + "')].outdated").value(contains(true)));
        var oldManifest = body(session(get("/api/projects/{id}/manifest", project), owner)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectSlug").value(slug))
                .andExpect(jsonPath("$.techStacks[0]").value("vue3"))
                .andExpect(jsonPath("$.rules[?(@.assetId == '" + rule + "')].outdated").value(contains(true)))
                .andExpect(jsonPath("$.assets[?(@.assetId == '" + skill + "')].contentHash")
                        .value(contains(firstSkill.get("contentHash").asText()))).andReturn());

        session(put("/api/projects/{id}/assets/{assetId}/upgrade", project, skill), owner,
                Map.of("assetVersionId", secondRule.get("id").asText())).andExpect(status().isBadRequest());
        session(put("/api/projects/{id}/assets/{assetId}/upgrade", project, skill), owner)
                .andExpect(status().isOk()).andExpect(jsonPath("$.versionNo").value(2))
                .andExpect(jsonPath("$.outdated").value(false));
        session(put("/api/projects/{id}/assets/{assetId}/upgrade", project, skill), owner).andExpect(status().isOk());
        session(put("/api/projects/{id}/rules/{assetId}/upgrade", project, rule), owner,
                Map.of("assetVersionId", secondRule.get("id").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.assetVersionId").value(secondRule.get("id").asText()));
        var newManifest = body(session(get("/api/projects/{id}/manifest", project), owner)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rules[?(@.assetId == '" + rule + "')].outdated").value(contains(false)))
                .andExpect(jsonPath("$.assets[?(@.assetId == '" + skill + "')].contentHash")
                        .value(contains(secondSkill.get("contentHash").asText()))).andReturn());
        assertThat(newManifest.get("mergedRulesHash").asText()).matches("[0-9a-f]{64}")
                .isNotEqualTo(oldManifest.get("mergedRulesHash").asText());

        String secondSkillVersion = secondSkill.get("id").asText();
        session(delete("/api/projects/{id}/assets/{versionId}", project, secondSkillVersion), owner)
                .andExpect(status().isNoContent());
        session(get("/api/projects/{id}/assets", project), owner).andExpect(jsonPath("$.length()").value(2));
        assertThat(jdbc.queryForList("""
                SELECT action FROM audit_logs WHERE target_id = ? AND actor_user_id = ? ORDER BY id
                """, String.class, project, owner.getId())).containsExactly("PROJECT_ASSET_BIND", "PROJECT_ASSET_BIND",
                "PROJECT_ASSET_BIND", "PROJECT_RULE_BIND", "PROJECT_ASSET_UPGRADE", "PROJECT_ASSET_UPGRADE");
    }

    @Test
    void enforcesBindingInvariantsInPostgresAsWellAsInTheApi() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String slug = "binding-" + UUID.randomUUID();
        String project = createProject(owner, slug, List.of());
        String draft = createAsset(owner, "SKILL", slug + "-draft", "ORGANIZATION", null, List.of());
        String rule = rule(owner, slug + "-rule", "PROJECT", null, List.of(),
                List.of(item("bundle.rule-only", "Rule", "REQUIRED")));
        String publishedRule = versionId(rule);
        session(post("/api/projects/{id}/assets", project), owner, Map.of("assetVersionId", publishedRule))
                .andExpect(status().isBadRequest());
        session(post("/api/projects/{id}/assets", project), owner, Map.of("assetVersionId", versionId(draft)))
                .andExpect(status().isBadRequest());

        String insert = "INSERT INTO project_assets(project_id, asset_id, asset_version_id, added_by) VALUES (?, ?, ?, ?)";
        databaseRejects(insert, "RULE 类型资产", UUID.fromString(project), UUID.fromString(rule),
                UUID.fromString(publishedRule), owner.getId());
        databaseRejects(insert, "项目只能选用已发布或已弃用", UUID.fromString(project), UUID.fromString(draft),
                UUID.fromString(versionId(draft)), owner.getId());
        databaseRejects(insert, "asset_id 与 asset_version_id 不匹配", UUID.fromString(project), UUID.fromString(draft),
                UUID.fromString(publishedRule), owner.getId());

        saveBody(draft, "Skill body", owner);
        bindVersion(project, "assets", publish(draft, owner).get("id").asText(), owner);
        session(post("/api/projects/{id}/assets", project), owner, Map.of("assetVersionId", versionId(draft)))
                .andExpect(status().isConflict());
        session(patch("/api/assets/{id}", draft), owner, Map.of("type", "RULE")).andExpect(status().isConflict());
        databaseRejects("UPDATE assets SET type = 'RULE' WHERE id = ?", "项目已绑定此套件资产", UUID.fromString(draft));
    }

    private String rule(User owner, String slug, String scope, String stack, List<String> tags,
                        List<Map<String, String>> items) throws Exception {
        String id = createAsset(owner, "RULE", slug, scope, stack, tags);
        session(put("/api/assets/{id}/draft/rule-items", id), owner, items).andExpect(status().isOk());
        publish(id, owner);
        return id;
    }

    private String versionId(String assetId) {
        return jdbc.queryForObject("SELECT id FROM asset_versions WHERE asset_id = ? ORDER BY version_no DESC LIMIT 1",
                UUID.class, UUID.fromString(assetId)).toString();
    }

    private org.springframework.test.web.servlet.ResultActions bindVersion(String projectId, String kind,
                                                                            String versionId, User owner) throws Exception {
        return session(post("/api/projects/{id}/" + kind, projectId), owner, Map.of("assetVersionId", versionId))
                .andExpect(status().isCreated());
    }

    private static Map<String, String> item(String key, String title, String level) {
        return Map.of("ruleKey", key, "title", title, "body", title + " details", "level", level);
    }
}
