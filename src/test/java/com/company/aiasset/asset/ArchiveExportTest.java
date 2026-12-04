package com.company.aiasset.asset;

import com.company.aiasset.PlatformApiTest;
import com.company.aiasset.storage.FileStorage;
import com.company.aiasset.user.User;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Transactional
@Import(ArchiveExportTest.InlineMvcTasks.class)
class ArchiveExportTest extends PlatformApiTest {
    private static final Path STORAGE = temporaryStorage();

    @Autowired FileStorage storage;
    @Autowired EntityManager entities;

    @TestConfiguration(proxyBeanMethods = false)
    static class InlineMvcTasks implements WebMvcConfigurer {
        @Override
        public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
            // MockMvc 保留异步分派，写流与断言共享真实数据库的回滚事务。
            configurer.setTaskExecutor(new TaskExecutorAdapter(Runnable::run));
        }
    }

    @DynamicPropertySource
    static void storageRoot(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", STORAGE::toString);
    }

    @BeforeEach
    void isolateStorage() {
        jdbc.update("DELETE FROM attachment_storage_settings");
    }

    @AfterAll
    static void removeStorage() throws IOException {
        try (var paths = Files.walk(STORAGE)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    @Test
    void streamsDefaultTraeBundleWithPinnedAssetsExactRuleHashAndCliUsage() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String slug = "trae-suite-" + UUID.randomUUID();
        User organizationAuthor = user(User.Role.AUTHOR);
        String existingOrganizationRule = createAsset(organizationAuthor, "RULE", slug + "-organization",
                "ORGANIZATION", null, List.of());
        String organizationKey = "org" + UUID.randomUUID().toString().replace("-", "") + ".existing";
        session(put("/api/assets/{id}/draft/rule-items", existingOrganizationRule), organizationAuthor,
                List.of(ruleItem(organizationKey, "既有组织规则", "保留组织规则。", List.of())))
                .andExpect(status().isOk());
        publish(existingOrganizationRule, organizationAuthor);
        String project = createProject(owner, slug, List.of("java"));
        String rule = createAsset(owner, "RULE", slug + "-rule", "PROJECT", null, List.of());
        session(put("/api/assets/{id}/draft/rule-items", rule), owner,
                List.of(ruleItem("java.workspace", "编码约束", "约束".repeat(3_100), List.of("src/**", "!src/test/**"))))
                .andExpect(status().isOk());
        JsonNode ruleVersion = publish(rule, owner);
        bind(project, "rules", ruleVersion, owner);

        String skillSlug = slug + "-skill";
        String skill = body(session(post("/api/assets"), owner, Map.of("slug", skillSlug, "name", "生成接口文档",
                "type", "SKILL", "summary", "说明: # \"引用\" \\路径\n下一行\t缩进"))
                .andExpect(status().isCreated()).andReturn()).get("id").asText();
        saveBody(skill, "运行 [脚本](scripts/guide.py)", owner);
        attach(skill, owner, "scripts/guide.py", "print('guide')\n");
        attach(skill, owner, "note.txt", "skill note");
        JsonNode pinnedSkill = publish(skill, owner);
        bind(project, "assets", pinnedSkill, owner);
        newDraft(skill, owner);
        saveBody(skill, "更新后的正文", owner);
        publish(skill, owner);

        String docSlug = slug + "-doc";
        String doc = createAsset(owner, "DOCUMENT", docSlug, "ORGANIZATION", null, List.of());
        saveBody(doc, "团队文档", owner);
        attach(doc, owner, "detail.txt", "document attachment");
        bind(project, "assets", publish(doc, owner), owner);
        String localMcp = mcp(project, owner, slug + "-local",
                "{\"mcpServers\":{\"local\":{\"command\":\"example-command\"}}}");
        String remoteMcp = mcp(project, owner, slug + "-remote",
                "{\"mcpServers\":{\"remote\":{\"url\":\"https://example.invalid/mcp\"}}}");

        String plain = body(session(post("/api/tokens"), owner, Map.of("name", "project export", "scopes",
                List.of("projects:read"))).andExpect(status().isCreated()).andReturn()).get("plainTextToken").asText();
        String manifest = body(mvc.perform(get("/api/projects/{id}/manifest", project)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + plain))
                .andExpect(status().isOk()).andReturn()).get("mergedRulesHash").asText();
        Map<String, String> zip = unzip(mvc.perform(get("/api/projects/{id}/bundle", project)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + plain))
                .andExpect(header().string("X-Asset-Warning", "rules-size-exceeds-recommended-20kb"))
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/zip")));

        String rules = zip.get(".trae/rules/project_rules.md");
        assertThat(rules).startsWith("<!-- Generated by AI Asset Platform | project: " + slug)
                .contains("强制规则（REQUIRED）", "java.workspace", "来源：项目级", "排除 `src/test/**`");
        assertThat(rules.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(18_000);
        assertThat(rules).contains(organizationKey);
        String skillRoot = ".trae/skills/" + skillSlug + "/";
        String skillFile = zip.get(skillRoot + "SKILL.md");
        assertThat(frontmatter(skillFile)).containsEntry("name", skillSlug)
                .containsEntry("description", "说明: # \"引用\" \\路径 下一行\t缩进");
        assertThat(skillFile).contains("version: v1", "运行 [脚本](scripts/guide.py)");
        assertThat(zip).containsEntry(skillRoot + "scripts/guide.py", "print('guide')\n")
                .containsEntry(skillRoot + "note.txt", "skill note")
                .containsEntry("docs/ai-assets/" + docSlug + "/files/detail.txt", "document attachment")
                .containsKey("docs/ai-assets/" + docSlug + "/README.md");

        JsonNode servers = json.readTree(zip.get(".trae/mcp.json")).get("mcpServers");
        assertThat(servers.get("local").get("command").asText()).isEqualTo("example-command");
        assertThat(servers.get("remote").get("url").asText()).isEqualTo("https://example.invalid/mcp");
        JsonNode lock = json.readTree(zip.get("ai-assets.lock.json"));
        assertThat(lock.get("schemaVersion").asInt()).isEqualTo(1);
        assertThat(lock.get("target").asText()).isEqualTo("trae");
        assertThat(lock.get("projectSlug").asText()).isEqualTo(slug);
        assertThat(lock.get("mergedRules").get("file").asText()).isEqualTo(".trae/rules/project_rules.md");
        assertThat(lock.get("mergedRules").get("hash").asText()).isEqualTo(manifest)
                .isEqualTo(AssetService.sha256(rules));
        assertThat(lock.get("assets").get(skillSlug).get("installedPath").asText()).isEqualTo(skillRoot);
        assertThat(lock.get("assets").get(skillSlug).get("contentHash").asText())
                .isEqualTo(pinnedSkill.get("contentHash").asText());
        assertThat(lock.get("assets").get(skillSlug).get("versionNo").asInt()).isEqualTo(1);
        assertThat(lock.at("/assets/" + skillSlug + "/type").asText()).isEqualTo("SKILL");
        assertThat(lock.at("/assets/" + docSlug + "/type").asText()).isEqualTo("DOCUMENT");
        assertThat(lock.at("/assets/" + slug + "-local/type").asText()).isEqualTo("MCP_CONFIG");

        assertThat(jdbc.queryForList("""
                SELECT DISTINCT channel || '/' || target_tool FROM asset_downloads WHERE user_id = ?
                """, String.class, owner.getId())).containsExactly("CLI/trae");
        Set<UUID> fixtureAssetIds = Set.of(UUID.fromString(rule), UUID.fromString(skill), UUID.fromString(doc),
                UUID.fromString(localMcp), UUID.fromString(remoteMcp));
        List<UUID> logged = jdbc.queryForList("SELECT asset_id FROM asset_downloads WHERE user_id = ?",
                UUID.class, owner.getId());
        assertThat(logged.stream().filter(fixtureAssetIds::contains).toList())
                .containsExactlyInAnyOrderElementsOf(fixtureAssetIds);
        assertThat(logged).contains(UUID.fromString(existingOrganizationRule));
        assertThat(jdbc.queryForObject("SELECT version_id FROM asset_downloads WHERE asset_id = ?",
                UUID.class, UUID.fromString(skill))).isEqualTo(UUID.fromString(pinnedSkill.get("id").asText()));
    }

    @Test
    void singleAssetTargetsKeepLegacyFlatRootsAndAvoidDoubleCountingLegacyWebDownloads() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String slug = "layout-" + UUID.randomUUID();
        String skill = createAsset(owner, "SKILL", slug, "ORGANIZATION", null, List.of());
        saveBody(skill, "Skill instructions", owner);
        String fileId = attach(skill, owner, "notes.txt", "references");
        publish(skill, owner);
        String export = "/api/assets/{id}/export";
        var flat = unzip(session(get(export, skill).param("target", "trae"), owner)
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/octet-stream")));
        assertThat(flat).containsOnlyKeys("SKILL.md", "notes.txt");
        assertThat(flat.get("SKILL.md")).startsWith("---\nname: " + slug + "\n")
                .contains("<!-- 来自团队 AI 资产库 -->", "Skill instructions");
        for (var entry : Map.of("trae", ".trae", "claude", ".claude", "cursor", ".cursor", "generic", ".agents").entrySet()) {
            Map<String, String> workspace = unzip(session(get(export, skill)
                    .param("layout", "workspace").param("target", entry.getKey()), owner));
            String root = entry.getValue() + "/skills/" + slug + "/";
            assertThat(workspace).containsOnlyKeys(root + "SKILL.md", root + "notes.txt");
            assertThat(frontmatter(workspace.get(root + "SKILL.md"))).containsEntry("name", slug);
        }
        session(post("/api/assets/{id}/download", skill), owner).andExpect(status().isNoContent());
        entities.flush();
        assertThat(jdbc.queryForList("SELECT target_tool FROM asset_downloads WHERE asset_id = ? AND channel = 'WEB'",
                String.class, UUID.fromString(skill))).containsExactlyInAnyOrder(null, "trae", "claude", "cursor", "generic");
        assertThat(jdbc.queryForObject("SELECT download_count FROM assets WHERE id = ?",
                Integer.class, UUID.fromString(skill))).isEqualTo(5);
        String plain = body(session(post("/api/tokens"), owner, Map.of("name", "CLI export", "scopes",
                List.of("assets:read"))).andExpect(status().isCreated()).andReturn()).get("plainTextToken").asText();
        mvc.perform(get("/api/assets/{id}/files/{fileId}", skill, fileId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + plain))
                .andExpect(status().isOk()).andExpect(content().string("references"));
        assertThat(unzip(mvc.perform(get(export, skill).header(HttpHeaders.AUTHORIZATION, "Bearer " + plain))))
                .containsOnlyKeys("SKILL.md", "notes.txt");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_downloads WHERE asset_id = ? AND channel = 'CLI'",
                Integer.class, UUID.fromString(skill))).isEqualTo(1);

        String document = createAsset(owner, "DOCUMENT", slug + "-doc", "ORGANIZATION", null, List.of());
        saveBody(document, "Original document", owner);
        attach(document, owner, "note.txt", "attachment");
        publish(document, owner);
        assertThat(unzip(session(get(export, document), owner))).containsOnlyKeys("README.md", "files/note.txt");
        assertThat(unzip(session(get(export, document).param("layout", "workspace"), owner)))
                .containsOnlyKeys("docs/ai-assets/" + slug + "-doc/README.md", "docs/ai-assets/" + slug + "-doc/files/note.txt");
        session(get(export, skill).param("layout", "workspace").param("target", "unknown"), owner)
                .andExpect(status().isBadRequest());
        session(get(export, skill).param("layout", "unknown"), owner).andExpect(status().isBadRequest());
    }

    @Test
    void cursorExportsGlobFrontmatterAndSeparatesProjectRulesByScope() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String slug = "cursor-suite-" + UUID.randomUUID();
        String project = createProject(owner, slug, List.of());
        String rule = createAsset(owner, "RULE", slug, "PROJECT", null, List.of());
        var javaGlobs = List.of("src/**/*.java", "!src/test/**");
        var javaRule = ruleItem("scope.java-one", "Java 约束一", "第一条", javaGlobs);
        session(put("/api/assets/{id}/draft/rule-items", rule), owner, List.of(javaRule)).andExpect(status().isOk());
        publish(rule, owner);
        String rulePath = ".cursor/rules/" + slug + ".mdc";
        var single = unzip(session(get("/api/assets/{id}/export", rule).param("layout", "workspace")
                .param("target", "cursor"), owner));
        assertThat(frontmatter(single.get(rulePath))).containsEntry("globs", "src/**/*.java,!src/test/**")
                .containsEntry("alwaysApply", false);
        assertThat(unzip(session(get("/api/assets/{id}/export", rule).param("layout", "workspace")
                .param("target", "claude"), owner))).containsOnlyKeys("CLAUDE.md");
        assertThat(unzip(session(get("/api/assets/{id}/export", rule).param("layout", "workspace")
                .param("target", "generic"), owner))).containsOnlyKeys("AGENTS.md");
        assertThat(unzip(session(get("/api/assets/{id}/export", rule).param("layout", "workspace"), owner)))
                .containsOnlyKeys(".trae/rules/" + slug + ".md");

        newDraft(rule, owner);
        session(put("/api/assets/{id}/draft/rule-items", rule), owner, List.of(javaRule,
                ruleItem("scope.java-two", "Java 约束二", "第二条", javaGlobs),
                ruleItem("scope.vue", "Vue 约束", "前端规则", List.of("web/**/*.vue")),
                ruleItem("scope.all", "全局约束", "全局规则", List.of()))).andExpect(status().isOk());
        bind(project, "rules", publish(rule, owner), owner);
        Map<String, String> bundle = unzip(session(get("/api/projects/{id}/bundle", project).param("target", "cursor"), owner)
                .andExpect(header().doesNotExist("X-Asset-Warning")));
        assertThat(bundle.get(".cursor/rules/project_rules.mdc")).contains("scope.all");
        String hashSuffix = AssetService.sha256(String.join("\0", javaGlobs)).substring(0, 16);
        String javaPath = ".cursor/rules/project_rules-" + hashSuffix + ".mdc";
        assertThat(bundle.get(javaPath)).contains("scope.java-one", "scope.java-two");
        assertThat(frontmatter(bundle.get(javaPath))).containsEntry("globs", "src/**/*.java,!src/test/**");
        JsonNode lock = json.readTree(bundle.get("ai-assets.lock.json"));
        assertThat(lock.get("mergedRules").get("files").get(javaPath).asText()).isEqualTo(AssetService.sha256(bundle.get(javaPath)));
        assertThat(unzip(session(get("/api/projects/{id}/bundle", project).param("target", "claude"), owner)))
                .containsKeys("CLAUDE.md", "ai-assets.lock.json");
        assertThat(unzip(session(get("/api/projects/{id}/bundle", project).param("target", "generic"), owner)))
                .containsKeys("AGENTS.md", "ai-assets.lock.json");
    }

    @Test
    void bundleFailsBeforeZipHeadersOrUsageWhenAnAttachmentIsMissing() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String slug = "missing-" + UUID.randomUUID();
        String project = createProject(owner, slug, List.of());
        String skill = createAsset(owner, "SKILL", slug + "-skill", "ORGANIZATION", null, List.of());
        String attachmentId = attach(skill, owner, "missing.txt", "blob");
        bind(project, "assets", publish(skill, owner), owner);
        String storageKey = jdbc.queryForObject("SELECT storage_key FROM asset_files WHERE id = ?",
                String.class, UUID.fromString(attachmentId));
        storage.delete(storageKey);
        session(get("/api/projects/{id}/bundle", project), owner).andExpect(status().isNotFound())
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION))
                .andExpect(jsonPath("$.message").value("附件内容缺失，无法完整导出"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_downloads WHERE user_id = ?",
                Integer.class, owner.getId())).isZero();
    }

    @Test
    void validatesMcpJsonAndRejectsConflictingServerNamesBeforeStreaming() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String slug = "mcp-" + UUID.randomUUID();
        String project = createProject(owner, slug, List.of());
        String one = mcp(project, owner, slug + "-one", "{\"mcpServers\":{\"same\":{\"command\":\"one\"}}}");
        mcp(project, owner, slug + "-two", "{\"mcpServers\":{\"same\":{\"command\":\"two\"}}}");
        session(get("/api/projects/{id}/bundle", project), owner).andExpect(status().isConflict())
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
        for (var target : Map.of("trae", ".trae/mcp.json", "claude", ".mcp.json",
                "cursor", ".cursor/mcp.json", "generic", "mcp.json").entrySet()) {
            Map<String, String> zip = unzip(session(get("/api/assets/{id}/export", one).param("layout", "workspace")
                    .param("target", target.getKey()), owner));
            assertThat(zip).containsOnlyKeys(target.getValue());
            assertThat(json.readTree(zip.get(target.getValue())).at("/mcpServers/same/command").asText()).isEqualTo("one");
        }
        String malformed = createAsset(owner, "MCP_CONFIG", slug + "-invalid", "ORGANIZATION", null, List.of());
        saveBody(malformed, "{\"mcpServers\":[]} {}", owner);
        publish(malformed, owner);
        session(get("/api/assets/{id}/export", malformed).param("layout", "workspace"), owner)
                .andExpect(status().isUnprocessableEntity()).andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
    }

    private String mcp(String project, User owner, String slug, String config) throws Exception {
        String asset = createAsset(owner, "MCP_CONFIG", slug, "ORGANIZATION", null, List.of());
        saveBody(asset, config, owner);
        bind(project, "assets", publish(asset, owner), owner);
        return asset;
    }

    private void bind(String project, String kind, JsonNode version, User owner) throws Exception {
        session(post("/api/projects/{id}/" + kind, project), owner, Map.of("assetVersionId", version.get("id").asText()))
                .andExpect(status().isCreated());
    }

    private String attach(String asset, User owner, String path, String text) throws Exception {
        byte[] contents = text.getBytes(StandardCharsets.UTF_8);
        return body(session(multipart("/api/assets/{id}/files", asset)
                .file(new MockMultipartFile("file", Path.of(path).getFileName().toString(), "text/plain", contents))
                .param("path", path), owner).andExpect(status().isCreated()).andReturn()).get("id").asText();
    }

    private Map<String, String> unzip(ResultActions response) throws Exception {
        var result = response.andExpect(status().isOk()).andExpect(request().asyncStarted()).andReturn();
        byte[] contents = mvc.perform(asyncDispatch(result)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        entities.flush();
        Map<String, String> files = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(contents), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                files.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return files;
    }

    private static Map<String, Object> frontmatter(String markdown) {
        assertThat(markdown).startsWith("---\n");
        int closing = markdown.indexOf("\n---\n", 4);
        assertThat(closing).isGreaterThan(4);
        return new Yaml(new SafeConstructor(new LoaderOptions())).load(markdown.substring(4, closing));
    }

    private static Map<String, Object> ruleItem(String key, String title, String body, List<String> globs) {
        return Map.of("ruleKey", key, "title", title, "body", body, "pathGlobs", globs, "level", "REQUIRED");
    }

    private static Path temporaryStorage() {
        try {
            return Files.createTempDirectory("asset-workspace-export-test-");
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }
}
