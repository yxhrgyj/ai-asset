package com.company.aiasset.mcp;

import com.company.aiasset.PlatformApiTest;
import com.company.aiasset.asset.AssetService;
import com.company.aiasset.user.User;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.mcp.calls-per-minute=12")
@Transactional
class McpIntegrationTest extends PlatformApiTest {
    @Autowired EntityManager entities;

    @Test
    void requiresMcpScopeAndNegotiatesBothVersionsOverStreamableHttp() throws Exception {
        User owner = user(User.Role.AUTHOR);
        var ping = Map.of("jsonrpc", "2.0", "method", "ping", "id", 7);
        mvc.perform(request(ping)).andExpect(status().isUnauthorized());
        session(request(ping), owner).andExpect(status().isUnauthorized());
        authenticated(request(ping), token(owner, "assets:read")).andExpect(status().isForbidden());
        String mcp = token(owner, "mcp:read");
        for (String version : List.of("2024-11-05", "2025-03-26")) {
            rpc(mcp, "initialize", Map.of("protocolVersion", version, "capabilities", Map.of(),
                    "clientInfo", Map.of("name", "integration-test", "version", "1.0")))
                    .andExpect(jsonPath("$.result.protocolVersion").value(version))
                    .andExpect(jsonPath("$.result.capabilities.tools.listChanged").value(false))
                    .andExpect(jsonPath("$.result.serverInfo.name").value("ai-asset-platform"));
        }
        authenticated(request(Map.of("jsonrpc", "2.0", "method", "notifications/initialized")), mcp)
                .andExpect(status().isAccepted()).andExpect(content().string(""));
        authenticated(request(ping).header(HttpHeaders.ORIGIN, "http://localhost"), mcp)
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(7));
        authenticated(request(ping).header(HttpHeaders.ORIGIN, "http://untrusted.invalid"), mcp)
                .andExpect(status().isForbidden());
        authenticated(request(ping).header("MCP-Protocol-Version", "unsupported"), mcp)
                .andExpect(status().isBadRequest());
        authenticated(get("/api/mcp").accept(MediaType.TEXT_EVENT_STREAM), mcp).andExpect(status().isMethodNotAllowed());
    }

    @Test
    void invokesEveryToolAndPersistsOnlySuccessfulAssetAndRuleConsumption() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String prefix = "mcp-fixture-" + UUID.randomUUID();
        String skillSlug = prefix + "-skill";
        String skill = createAsset(owner, "SKILL", skillSlug, "ORGANIZATION", null, List.of("documentation"));
        saveBody(skill, "# 团队文档助手", owner);
        addInlineFile(skill, "templates/guide.md", "text/markdown", "文本内容");
        var skillVersion = publish(skill, owner);
        newDraft(skill, owner);
        saveBody(skill, "Private draft body", owner);

        String project = createProject(owner, prefix, List.of("Java"));
        session(post("/api/projects/{id}/assets", project), owner, Map.of("assetVersionId", skillVersion.get("id").asText()))
                .andExpect(status().isCreated());
        String ruleSlug = prefix + "-tech";
        String rule = createAsset(owner, "RULE", ruleSlug, "TECH_STACK", "JAVA", List.of());
        String ruleKey = "mcp" + UUID.randomUUID().toString().replace("-", "") + ".required";
        session(put("/api/assets/{id}/draft/rule-items", rule), owner,
                List.of(Map.of("ruleKey", ruleKey, "title", "技术栈约束", "body", "保持发布状态", "level", "REQUIRED")))
                .andExpect(status().isOk());
        var ruleVersion = publish(rule, owner);

        String token = token(owner, "mcp:read");
        rpc(token, "initialize", Map.of("protocolVersion", "2025-03-26")).andExpect(jsonPath("$.result").exists());
        rpc(token, "tools/list", Map.of()).andExpect(jsonPath("$.result.tools[*].name").value(containsInAnyOrder(
                "search_assets", "get_asset", "get_asset_file", "get_project_rules", "list_project_assets")));

        JsonNode search = tool(token, "search_assets", Map.of("query", prefix, "type", "RULE", "techStack", "java", "limit", 5));
        assertThat(StreamSupport.stream(search.spliterator(), false).map(value -> value.get("slug").asText()))
                .contains(ruleSlug).doesNotContain(skillSlug);
        JsonNode asset = tool(token, "get_asset", Map.of("slug", skillSlug, "versionNo", 1));
        assertThat(asset.at("/asset/slug").asText()).isEqualTo(skillSlug);
        assertThat(asset.get("body").asText()).isEqualTo("# 团队文档助手");
        assertThat(asset.at("/files/0/relativePath").asText()).isEqualTo("templates/guide.md");
        assertThat(asset.get("contentHash").asText()).isEqualTo(skillVersion.get("contentHash").asText());
        JsonNode file = tool(token, "get_asset_file", Map.of("slug", skillSlug, "relativePath", "templates/guide.md"));
        assertThat(file.get("text").asText()).isEqualTo("文本内容");
        JsonNode manifest = tool(token, "list_project_assets", Map.of("projectSlug", prefix));
        assertThat(manifest.at("/assets/0/slug").asText()).isEqualTo(skillSlug);
        assertThat(manifest.at("/assets/0/versionNo").asInt()).isEqualTo(1);
        var rules = authenticated(request(envelope("tools/call", Map.of("name", "get_project_rules",
                "arguments", Map.of("projectSlug", prefix)))).header("X-Client-Tool", "Cursor"), token);
        assertThat(toolValue(rules).get("markdown").asText()).contains(ruleKey, "技术栈约束");
        entities.flush();
        assertThat(usage(owner, skillVersion)).containsExactly("MCP/trae");
        assertThat(usage(owner, ruleVersion)).containsExactly("MCP/cursor");
    }

    @Test
    void excludesDraftsArchivedAndDeprecatedVersionsAndRejectsUnsafeFileRequests() throws Exception {
        User owner = user(User.Role.AUTHOR);
        User outsider = user(User.Role.AUTHOR);
        String prefix = "mcp-hidden-" + UUID.randomUUID();
        String draftSlug = prefix + "-draft";
        createAsset(owner, "SKILL", draftSlug, "ORGANIZATION", null, List.of());
        String archivedSlug = prefix + "-archived";
        String archived = createAsset(owner, "SKILL", archivedSlug, "ORGANIZATION", null, List.of());
        saveBody(archived, "Archived body", owner);
        publish(archived, owner);
        session(post("/api/assets/{id}/archive", archived), owner).andExpect(status().isNoContent());

        String publishedSlug = prefix + "-published";
        String asset = createAsset(owner, "SKILL", publishedSlug, "ORGANIZATION", null, List.of());
        saveBody(asset, "Safe published body", owner);
        addInlineFile(asset, "book.pdf", "application/pdf", "not a text attachment");
        var version = publish(asset, owner);
        newDraft(asset, owner);
        var project = createProject(owner, prefix, List.of());
        session(post("/api/projects/{id}/assets", project), owner, Map.of("assetVersionId", version.get("id").asText()))
                .andExpect(status().isCreated());

        String mcp = token(owner, "mcp:read", "assets:publish");
        JsonNode search = tool(mcp, "search_assets", Map.of("query", prefix, "type", "SKILL", "limit", 20));
        assertThat(StreamSupport.stream(search.spliterator(), false).map(value -> value.get("slug").asText()))
                .contains(publishedSlug).doesNotContain(draftSlug, archivedSlug);
        failedTool(mcp, "get_asset", Map.of("slug", draftSlug));
        failedTool(mcp, "get_asset", Map.of("slug", archivedSlug));
        failedTool(mcp, "get_asset", Map.of("slug", publishedSlug, "versionNo", 2));
        failedTool(mcp, "get_asset_file", Map.of("slug", publishedSlug, "relativePath", "../book.pdf"));
        failedTool(mcp, "get_asset_file", Map.of("slug", publishedSlug, "relativePath", "C:\\book.pdf"));
        failedTool(mcp, "get_asset_file", Map.of("slug", publishedSlug, "relativePath", "book.pdf"));
        failedTool(token(outsider, "mcp:read"), "get_project_rules", Map.of("projectSlug", prefix));

        entities.flush();
        jdbc.update("UPDATE asset_versions SET status = 'DEPRECATED' WHERE id = ?", UUID.fromString(version.get("id").asText()));
        entities.clear();
        failedTool(mcp, "get_asset", Map.of("slug", publishedSlug, "versionNo", 1));
        assertThat(tool(mcp, "list_project_assets", Map.of("projectSlug", prefix)).get("assets").isEmpty()).isTrue();
        assertThat(usage(owner, version)).isEmpty();
    }

    @Test
    void handlesRpcErrorsBatchNotificationsAndUtf8ResponseLimitAndRateLimit() throws Exception {
        User owner = user(User.Role.AUTHOR);
        String mcp = token(owner, "mcp:read");
        authenticated(post("/api/mcp").contentType(MediaType.APPLICATION_JSON).content("{"), mcp)
                .andExpect(status().isOk()).andExpect(jsonPath("$.error.code").value(-32700));
        rpc(mcp, "nonexistent", Map.of()).andExpect(jsonPath("$.error.code").value(-32601));
        rpc(mcp, "tools/call", Map.of("name", "get_asset", "arguments", Map.of("versionNo", 0)))
                .andExpect(jsonPath("$.error.code").value(-32602));
        authenticated(request(List.of(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"),
                        Map.of("jsonrpc", "2.0", "method", "ping", "id", "ping"))), mcp)
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value("ping"));

        String slug = "mcp-large-" + UUID.randomUUID();
        String asset = createAsset(owner, "DOCUMENT", slug, "ORGANIZATION", null, List.of());
        saveBody(asset, "超".repeat(67_000), owner);
        var version = publish(asset, owner);
        rpc(mcp, "tools/call", Map.of("name", "get_asset", "arguments", Map.of("slug", slug)))
                .andExpect(jsonPath("$.result.isError").value(true))
                .andExpect(jsonPath("$.result.content[0].text").value(org.hamcrest.Matchers.containsString("200 KB")));
        assertThat(usage(owner, version)).isEmpty();

        String rateToken = token(owner, "mcp:read");
        for (int count = 0; count < 12; count++) {
            tool(rateToken, "search_assets", Map.of("query", slug + "-not-found", "limit", 1));
        }
        rpc(rateToken, "tools/call", Map.of("name", "search_assets"))
                .andExpect(jsonPath("$.result.isError").value(true))
                .andExpect(jsonPath("$.result.content[0].text").value(org.hamcrest.Matchers.containsString("过于频繁")));
    }

    private void addInlineFile(String assetId, String path, String mime, String text) {
        UUID versionId = jdbc.queryForObject("SELECT id FROM asset_versions WHERE asset_id = ?", UUID.class,
                UUID.fromString(assetId));
        jdbc.update("""
                INSERT INTO asset_files (asset_version_id, relative_path, mime_type, size_bytes, content_hash, text_content)
                VALUES (?, ?, ?, ?, ?, ?)
                """, versionId, path, mime, text.getBytes(StandardCharsets.UTF_8).length, AssetService.sha256(text), text);
    }

    private List<String> usage(User actor, JsonNode version) {
        return jdbc.queryForList("""
                SELECT channel || '/' || target_tool FROM asset_downloads WHERE user_id = ? AND version_id = ?
                """, String.class, actor.getId(), UUID.fromString(version.get("id").asText()));
    }

    private String token(User user, String... scopes) throws Exception {
        return body(session(post("/api/tokens"), user, Map.of("name", "MCP integration", "scopes", List.of(scopes)))
                .andExpect(status().isCreated()).andReturn()).get("plainTextToken").asText();
    }

    private JsonNode tool(String token, String name, Map<String, ?> args) throws Exception {
        return toolValue(rpc(token, "tools/call", Map.of("name", name, "arguments", args)));
    }

    private JsonNode toolValue(ResultActions request) throws Exception {
        JsonNode output = body(request.andExpect(jsonPath("$.result.isError").value(false)).andReturn());
        return json.readTree(output.at("/result/content/0/text").asText());
    }

    private void failedTool(String token, String name, Map<String, ?> args) throws Exception {
        rpc(token, "tools/call", Map.of("name", name, "arguments", args)).andExpect(jsonPath("$.result.isError").value(true));
    }

    private ResultActions rpc(String token, String method, Object params) throws Exception {
        return authenticated(request(envelope(method, params)), token).andExpect(status().isOk());
    }

    private static Map<String, ?> envelope(String method, Object params) {
        return Map.of("jsonrpc", "2.0", "id", 1, "method", method, "params", params);
    }

    private MockHttpServletRequestBuilder request(Object payload) throws Exception {
        return post("/api/mcp").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM).content(json.writeValueAsBytes(payload));
    }

    private ResultActions authenticated(MockHttpServletRequestBuilder request, String token) throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }
}
