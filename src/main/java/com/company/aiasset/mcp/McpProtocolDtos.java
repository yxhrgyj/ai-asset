package com.company.aiasset.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;

import java.util.List;
import java.util.Map;

final class McpProtocolDtos {
    static final String JSON_RPC = "2.0";
    static final String CURRENT_VERSION = "2025-03-26";
    static final String LEGACY_VERSION = "2024-11-05";

    private McpProtocolDtos() {}

    static boolean supportsVersion(String version) {
        return CURRENT_VERSION.equals(version) || LEGACY_VERSION.equals(version);
    }

    record Reply(String jsonrpc, JsonNode id,
                 @JsonInclude(JsonInclude.Include.NON_NULL) Object result,
                 @JsonInclude(JsonInclude.Include.NON_NULL) RpcError error) {
        static Reply success(JsonNode id, Object value) {
            return new Reply(JSON_RPC, id, value, null);
        }

        static Reply failure(JsonNode id, int code, String message) {
            return new Reply(JSON_RPC, id == null ? NullNode.instance : id, null, new RpcError(code, message));
        }
    }

    record RpcError(int code, String message) {}
    record Tool(String name, String description, Map<String, ?> inputSchema) {}
    record TextContent(String type, String text) {}
    record ToolResult(List<TextContent> content, boolean isError) {
        static ToolResult text(String text, boolean error) {
            return new ToolResult(List.of(new TextContent("text", text)), error);
        }
    }
}
