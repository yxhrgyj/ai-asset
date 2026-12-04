package com.company.aiasset.mcp;

import com.company.aiasset.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/mcp")
public class McpController {
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");
    private final McpDispatcher dispatcher;
    private final Set<String> allowedOrigins;

    public McpController(McpDispatcher dispatcher, @Value("${app.mcp.allowed-origins:}") String allowedOrigins) {
        this.dispatcher = dispatcher;
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(",")).map(String::strip)
                .filter(value -> !value.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> post(@RequestBody(required = false) String message,
                                  @RequestHeader(value = "X-Client-Tool", required = false) String target,
                                  @RequestHeader(value = "MCP-Protocol-Version", required = false) String version,
                                  CurrentUser current, HttpServletRequest request) {
        validateOrigin(request);
        if (version != null && !McpProtocolDtos.supportsVersion(version)) {
            return ResponseEntity.badRequest().body(McpProtocolDtos.Reply.failure(null, -32600, "Unsupported MCP protocol version"));
        }
        Object result = dispatcher.dispatch(message, current, target);
        return result == null ? ResponseEntity.accepted().build() : ResponseEntity.ok(result);
    }

    @GetMapping
    public ResponseEntity<Void> get(HttpServletRequest request) {
        validateOrigin(request);
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST").build();
    }

    private void validateOrigin(HttpServletRequest request) {
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin == null || allowedOrigins.contains(origin)) return;
        try {
            URI uri = URI.create(origin);
            String host = uri.getHost();
            int port = uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
            if (host != null && LOOPBACK.contains(host.toLowerCase(java.util.Locale.ROOT))
                    && host.equalsIgnoreCase(request.getServerName()) && port == request.getServerPort()
                    && request.getScheme().equalsIgnoreCase(uri.getScheme()) && uri.getRawUserInfo() == null
                    && uri.getRawPath().isEmpty() && uri.getRawQuery() == null && uri.getRawFragment() == null) return;
        } catch (IllegalArgumentException ignored) {
            // 非法 Origin 与不受信任的来源使用相同响应。
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "MCP Origin 不在允许范围内");
    }
}
