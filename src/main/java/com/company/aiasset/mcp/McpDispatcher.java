package com.company.aiasset.mcp;

import com.company.aiasset.asset.AssetDownload;
import com.company.aiasset.asset.AssetService;
import com.company.aiasset.security.CurrentUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.company.aiasset.mcp.McpProtocolDtos.*;

@Service
public class McpDispatcher {
    private static final Logger log = LoggerFactory.getLogger(McpDispatcher.class);
    private static final int MAX_TOOL_TEXT_BYTES = 200_000;
    private static final Set<String> CLIENT_TOOLS = Set.of("trae", "claude", "cursor", "generic");
    private final ObjectMapper json;
    private final ObjectReader reader;
    private final McpToolRegistry tools;
    private final AssetService assets;

    public McpDispatcher(ObjectMapper json, McpToolRegistry tools, AssetService assets) {
        this.json = json;
        this.reader = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        this.tools = tools;
        this.assets = assets;
    }

    Object dispatch(String text, CurrentUser current, String target) {
        JsonNode message;
        try {
            message = text == null ? null : reader.readTree(text);
        } catch (JsonProcessingException error) {
            return Reply.failure(null, -32700, "Parse error");
        }
        if (message == null || message.isMissingNode()) return Reply.failure(null, -32700, "Parse error");
        if (!message.isArray()) return dispatchOne(message, current, target);
        if (message.isEmpty()) return Reply.failure(null, -32600, "Invalid Request");

        List<Reply> replies = new ArrayList<>();
        for (JsonNode entry : message) {
            Reply result = dispatchOne(entry, current, target);
            if (result != null) replies.add(result);
        }
        return replies.isEmpty() ? null : replies;
    }

    private Reply dispatchOne(JsonNode message, CurrentUser current, String target) {
        JsonNode id = message.get("id");
        JsonNode method = message.get("method");
        if (!message.isObject() || !JSON_RPC.equals(message.path("jsonrpc").asText())
                || method == null || !method.isTextual()
                || (id != null && !(id.isTextual() || id.isNumber()))) {
            return Reply.failure(null, -32600, "Invalid Request");
        }
        if (id == null) return null;
        JsonNode params = message.get("params");
        if (params == null) params = JsonNodeFactory.instance.objectNode();
        if (!params.isObject()) return Reply.failure(id, -32602, "params 必须是对象");

        try {
            return switch (method.asText()) {
                case "initialize" -> Reply.success(id, initialize(params));
                case "ping" -> Reply.success(id, Map.of());
                case "tools/list" -> Reply.success(id, Map.of("tools", tools.definitions()));
                case "tools/call" -> Reply.success(id, call(params, current, target));
                default -> Reply.failure(id, -32601, "Method not found");
            };
        } catch (IllegalArgumentException error) {
            return Reply.failure(id, -32602, error.getMessage());
        } catch (RuntimeException | JsonProcessingException error) {
            log.warn("MCP request failed", error);
            return Reply.failure(id, -32603, "Internal error");
        }
    }

    private static Map<String, Object> initialize(JsonNode params) {
        JsonNode version = params.get("protocolVersion");
        if (version == null || !version.isTextual()) throw new IllegalArgumentException("缺少 protocolVersion");
        return Map.of("protocolVersion", supportsVersion(version.asText()) ? version.asText() : CURRENT_VERSION,
                "capabilities", Map.of("tools", Map.of("listChanged", false)),
                "serverInfo", Map.of("name", "ai-asset-platform", "version", "0.1.0"));
    }

    private ToolResult call(JsonNode params, CurrentUser current, String target) throws JsonProcessingException {
        JsonNode name = params.get("name");
        if (name == null || !name.isTextual()) throw new IllegalArgumentException("缺少工具名称");
        JsonNode arguments = params.get("arguments");
        if (arguments == null) arguments = JsonNodeFactory.instance.objectNode();
        if (!arguments.isObject()) throw new IllegalArgumentException("arguments 必须是对象");
        try {
            McpToolRegistry.ToolData data = tools.call(name.asText(), arguments, current);
            String text = json.writeValueAsString(data.value());
            if (text.getBytes(StandardCharsets.UTF_8).length > MAX_TOOL_TEXT_BYTES) {
                return ToolResult.text("工具响应超过 200 KB，请缩小查询范围或使用网页下载。", true);
            }
            if (!data.versions().isEmpty()) {
                String clientTool = target == null ? "trae" : target.strip().toLowerCase(Locale.ROOT);
                assets.recordExportDownloads(data.versions(), current.user().getId(), AssetDownload.Channel.MCP,
                        CLIENT_TOOLS.contains(clientTool) ? clientTool : "trae");
            }
            return ToolResult.text(text, false);
        } catch (ResponseStatusException error) {
            return ToolResult.text(error.getReason() == null ? "工具取用失败" : error.getReason(), true);
        }
    }
}
