package com.company.aiasset.mcp;

import com.company.aiasset.asset.*;
import com.company.aiasset.project.Project;
import com.company.aiasset.project.ProjectBundleService;
import com.company.aiasset.project.ProjectRepository;
import com.company.aiasset.rule.ProjectRuleMarkdown;
import com.company.aiasset.rule.RuleItemDto;
import com.company.aiasset.rule.RuleItemRepository;
import com.company.aiasset.rule.RuleMarkdownParser;
import com.company.aiasset.rule.RuleMergeService;
import com.company.aiasset.security.CurrentUser;
import com.company.aiasset.storage.FileStorage;
import com.company.aiasset.storage.UploadPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.company.aiasset.mcp.McpProtocolDtos.Tool;

@Service
public class McpToolRegistry {
    private static final int MAX_FILE_BYTES = 512 * 1024;
    private static final int WINDOW_SECONDS = 60;
    private static final Set<String> SOURCE_MIME = Set.of("application/json", "application/xml", "application/yaml",
            "application/javascript", "application/typescript", "application/sql", "application/x-yaml");
    private static final Map<String, String> TEXT = Map.of("type", "string");
    private static final Map<String, Object> VERSION = Map.of("type", "integer", "minimum", 1);
    private static final Map<String, Map<String, String>> PROJECT_ARG = Map.of("projectSlug", TEXT);
    private static final List<Tool> TOOLS = List.of(
            tool("search_assets", "查找已发布的团队 AI 资产", Map.of(
                    "query", Map.of("type", "string", "maxLength", 100),
                    "type", enumSchema(Asset.Type.values()), "scope", enumSchema(Asset.Scope.values()),
                    "techStack", TEXT, "limit", Map.of("type", "integer", "minimum", 1, "maximum", 20)), List.of()),
            tool("get_asset", "获取已发布资产正文和附件清单",
                    Map.of("slug", TEXT, "versionNo", VERSION), List.of("slug")),
            tool("get_asset_file", "读取已发布版本的小型文本附件",
                    Map.of("slug", TEXT, "relativePath", TEXT, "versionNo", VERSION), List.of("slug", "relativePath")),
            tool("get_project_rules", "获取有权访问项目的三层合并规则", PROJECT_ARG, List.of("projectSlug")),
            tool("list_project_assets", "列出有权访问项目的已发布规则和资产", PROJECT_ARG, List.of("projectSlug")));

    private final AssetRepository assets;
    private final AssetVersionRepository versions;
    private final AssetFileRepository files;
    private final RuleItemRepository ruleItems;
    private final FileStorage storage;
    private final ProjectRepository projects;
    private final RuleMergeService rules;
    private final ProjectBundleService bundles;
    private final int callsPerMinute;
    private final Map<UUID, CallWindow> windows = new ConcurrentHashMap<>();
    private final AtomicLong nextWindowCleanup = new AtomicLong();

    public McpToolRegistry(AssetRepository assets, AssetVersionRepository versions, AssetFileRepository files,
                           RuleItemRepository ruleItems, FileStorage storage, ProjectRepository projects,
                           RuleMergeService rules, ProjectBundleService bundles,
                           @Value("${app.mcp.calls-per-minute:120}") int callsPerMinute) {
        this.assets = assets;
        this.versions = versions;
        this.files = files;
        this.ruleItems = ruleItems;
        this.storage = storage;
        this.projects = projects;
        this.rules = rules;
        this.bundles = bundles;
        if (callsPerMinute < 1) throw new IllegalArgumentException("app.mcp.calls-per-minute must be positive");
        this.callsPerMinute = callsPerMinute;
    }

    List<Tool> definitions() { return TOOLS; }

    record ToolData(Object value, List<AssetVersion> versions) {
        ToolData(Object value) { this(value, List.of()); }
    }

    ToolData call(String name, JsonNode args, CurrentUser current) {
        checkRate(current.tokenId());
        return switch (name) {
            case "search_assets" -> new ToolData(search(args));
            case "get_asset" -> getAsset(args);
            case "get_asset_file" -> new ToolData(getFile(args));
            case "get_project_rules" -> projectRules(project(args, current));
            case "list_project_assets" -> new ToolData(bundles.publishedManifest(project(args, current)));
            default -> throw new IllegalArgumentException("工具不存在");
        };
    }

    private List<SearchEntry> search(JsonNode args) {
        String query = optionalText(args, "query");
        if (query != null && query.length() > 100) throw new IllegalArgumentException("query 最长为 100 字符");
        String type = enumValue(args, "type", Asset.Type.class);
        String scope = enumValue(args, "scope", Asset.Scope.class);
        String stack = optionalText(args, "techStack");
        Integer limit = positiveInt(args, "limit");
        if (limit != null && limit > 20) throw new IllegalArgumentException("limit 必须介于 1 和 20");
        List<Asset> matched = assets.searchPublished(query, type, scope, null, stack,
                PageRequest.of(0, limit == null ? 10 : limit)).getContent();
        if (matched.isEmpty()) return List.of();
        Map<UUID, AssetVersion> latest = versions.findLatestPublishedForAssets(matched.stream().map(Asset::getId).toList())
                .stream().collect(Collectors.toMap(AssetVersion::getAssetId, Function.identity()));
        return matched.stream().filter(asset -> latest.containsKey(asset.getId()))
                .map(asset -> new SearchEntry(asset.getSlug(), asset.getName(), asset.getType(), asset.getScope(),
                        asset.getTechStack(), asset.getSummary(), latest.get(asset.getId()).getVersionNo(),
                        Arrays.stream(asset.getTags()).filter(Objects::nonNull).toList())).toList();
    }

    private ToolData getAsset(JsonNode arguments) {
        PublishedAsset asset = publishedAsset(arguments);
        AssetVersion version = asset.version();
        String markdown = version.getBody();
        if (asset.asset().getType() == Asset.Type.RULE && (markdown == null || markdown.isBlank())) {
            markdown = RuleMarkdownParser.render(ruleItems.findByAssetVersionIdOrderBySortOrderAscRuleKeyAsc(version.getId())
                    .stream().map(RuleItemDto::of).toList());
        }
        List<AssetDto.FileInfo> manifest = files.findByAssetVersionIdOrderByRelativePath(version.getId()).stream()
                .map(AssetDto::of).toList();
        return new ToolData(new AssetContent(AssetDto.of(asset.asset()), version.getVersionNo(),
                version.getContentHash(), markdown, manifest), List.of(version));
    }

    private FileContent getFile(JsonNode args) {
        String path = UploadPolicy.safePath(requiredText(args, "relativePath"), 4);
        PublishedAsset published = publishedAsset(args);
        AssetFile attachment = files.findByAssetVersionIdAndRelativePath(published.version().getId(), path)
                .orElseThrow(() -> unavailable("附件不存在"));
        String mime = attachment.getMimeType().split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (attachment.getSizeBytes() > MAX_FILE_BYTES || !(mime.startsWith("text/") || SOURCE_MIME.contains(mime))) {
            throw unavailable("该附件不是可读取的小型文本文件，请通过网页下载");
        }
        String text = readText(attachment);
        return new FileContent(path, attachment.getMimeType(), attachment.getContentHash(), text);
    }

    private String readText(AssetFile file) {
        try {
            byte[] bytes;
            if (file.getTextContent() != null) {
                bytes = file.getTextContent().getBytes(StandardCharsets.UTF_8);
            } else {
                try (var input = storage.open(file.getStorageKey())) {
                    bytes = input.readNBytes(MAX_FILE_BYTES + 1);
                }
            }
            if (bytes.length > MAX_FILE_BYTES) throw unavailable("附件超过 512 KB，请通过网页下载");
            String content = decode(bytes);
            if (content.indexOf('\0') >= 0) throw unavailable("该附件包含二进制内容，请通过网页下载");
            return content;
        } catch (IOException error) {
            throw unavailable("附件无法作为文本读取，请通过网页下载");
        }
    }

    private static String decode(byte[] bytes) throws CharacterCodingException {
        Charset charset = StandardCharsets.UTF_8;
        int offset = 0;
        if (bytes.length >= 2) {
            int bom = ((bytes[0] & 0xff) << 8) | (bytes[1] & 0xff);
            if (bom == 0xfffe || bom == 0xfeff) {
                charset = bom == 0xfffe ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE;
                offset = 2;
            }
        }
        return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
    }

    private PublishedAsset publishedAsset(JsonNode args) {
        String slug = requiredText(args, "slug");
        Integer versionNo = positiveInt(args, "versionNo");
        Asset asset = assets.findBySlug(slug).filter(found -> !found.isArchived())
                .orElseThrow(() -> unavailable("资产不存在或未发布"));
        Optional<AssetVersion> version = versionNo == null ? versions.findLatestPublished(asset.getId())
                : versions.findByAssetIdAndVersionNoAndStatus(asset.getId(), versionNo, AssetVersion.Status.PUBLISHED);
        return new PublishedAsset(asset, version.orElseThrow(() -> unavailable("资产不存在或未发布")));
    }

    private Project project(JsonNode args, CurrentUser current) {
        return projects.findBySlug(requiredText(args, "projectSlug"))
                .filter(project -> !project.isArchived() && project.isVisibleTo(current.user()))
                .orElseThrow(() -> unavailable("项目不存在或无权访问"));
    }

    private ToolData projectRules(Project project) {
        var merged = rules.mergePublishedRulesForProject(project);
        var dto = merged.dto();
        String markdown = ProjectRuleMarkdown.render(project.getSlug(), "trae", dto.rules());
        var result = new ProjectRules(project.getSlug(), markdown, dto.orgCount(), dto.techStackCount(),
                dto.projectCount(), dto.mergedCount());
        return new ToolData(result, merged.usedVersions());
    }

    private void checkRate(UUID token) {
        long now = Instant.now().getEpochSecond();
        long cleanup = nextWindowCleanup.get();
        if (now >= cleanup && nextWindowCleanup.compareAndSet(cleanup, now + WINDOW_SECONDS)) {
            windows.entrySet().removeIf(entry -> now - entry.getValue().startedAt() >= WINDOW_SECONDS);
        }
        windows.compute(token, (key, window) -> {
            if (window == null || now - window.startedAt() >= WINDOW_SECONDS) return new CallWindow(now, 1);
            if (window.count() >= callsPerMinute) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "工具调用过于频繁，请稍后重试");
            }
            return new CallWindow(window.startedAt(), window.count() + 1);
        });
    }

    private static ResponseStatusException unavailable(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    private static String optionalText(JsonNode args, String field) {
        JsonNode value = args.get(field);
        if (value == null) return null;
        if (!value.isTextual()) throw new IllegalArgumentException(field + " 必须是字符串");
        return value.asText().isBlank() ? null : value.asText().strip();
    }

    private static String requiredText(JsonNode args, String field) {
        String value = optionalText(args, field);
        if (value == null) throw new IllegalArgumentException("缺少 " + field);
        return value;
    }

    private static Integer positiveInt(JsonNode args, String field) {
        JsonNode value = args.get(field);
        if (value == null) return null;
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 1) {
            throw new IllegalArgumentException(field + " 必须为正整数");
        }
        return value.intValue();
    }

    private static <E extends Enum<E>> String enumValue(JsonNode args, String field, Class<E> kind) {
        String value = optionalText(args, field);
        if (value == null) return null;
        try {
            return Enum.valueOf(kind, value).name();
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(field + " 无效");
        }
    }

    private static Map<String, ?> enumSchema(Enum<?>[] values) {
        return Map.of("type", "string", "enum", Arrays.stream(values).map(Enum::name).toList());
    }

    private static Tool tool(String name, String description, Map<String, ?> properties, List<String> required) {
        return new Tool(name, description, Map.of("type", "object", "properties", properties, "required", required));
    }

    private record SearchEntry(String slug, String name, Asset.Type type, Asset.Scope scope, String techStack,
                               String summary, int latestVersionNo, List<String> tags) {}
    private record AssetContent(AssetDto.Summary asset, int versionNo, String contentHash, String body,
                                List<AssetDto.FileInfo> files) {}
    private record FileContent(String relativePath, String mimeType, String contentHash, String text) {}
    private record PublishedAsset(Asset asset, AssetVersion version) {}
    private record ProjectRules(String projectSlug, String markdown, int orgCount, int techStackCount,
                                int projectCount, int mergedCount) {}
    private record CallWindow(long startedAt, int count) {}
}
