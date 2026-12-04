package com.company.aiasset.asset;

import com.company.aiasset.project.MergedRuleItemDto;
import com.company.aiasset.project.ProjectAsset;
import com.company.aiasset.project.ProjectBundleService;
import com.company.aiasset.rule.RuleItemDto;
import com.company.aiasset.rule.RuleItemRepository;
import com.company.aiasset.rule.RuleMarkdownParser;
import com.company.aiasset.security.CurrentUser;
import com.company.aiasset.storage.FileStorage;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class AssetExportCompiler {
    private static final Logger log = LoggerFactory.getLogger(AssetExportCompiler.class);
    private static final MediaType ZIP = MediaType.parseMediaType("application/zip");
    private static final Map<String, TargetAdapter> TARGETS = Map.of(
            "trae", TargetAdapter.TRAE, "claude", TargetAdapter.CLAUDE,
            "cursor", TargetAdapter.CURSOR, "generic", TargetAdapter.GENERIC);

    private final AssetFileRepository attachments;
    private final RuleItemRepository ruleItems;
    private final FileStorage storage;
    private final AssetService assets;
    private final ObjectMapper json;
    private final ObjectReader mcpReader;

    public AssetExportCompiler(AssetFileRepository attachments, RuleItemRepository ruleItems, FileStorage storage,
                               AssetService assets, ObjectMapper json) {
        this.attachments = attachments;
        this.ruleItems = ruleItems;
        this.storage = storage;
        this.assets = assets;
        this.json = json;
        this.mcpReader = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    ResponseEntity<StreamingResponseBody> asset(Asset asset, AssetVersion version, String layout, String requestedTarget,
                                               CurrentUser current, boolean download) {
        String filename = asset.getSlug() + "-v" + version.getVersionNo() + ".zip";
        boolean published = version.getStatus() == AssetVersion.Status.PUBLISHED;
        if ("flat".equals(layout)) {
            ZipExportArchive archive = new ZipExportArchive(false);
            boolean skill = asset.getType() == Asset.Type.SKILL;
            String frontmatter = skill ? ExportMarkdown.skillFrontmatter(asset, true) : "";
            archive.text(skill ? "SKILL.md" : "README.md",
                    frontmatter + ExportMarkdown.legacyHeader(asset, version) + markdownBody(version));
            addAttachments(archive, version, skill ? "" : "files/");
            // 旧网页在下载完成后调用 POST /download 记账。
            List<AssetVersion> track = published && current.apiToken() ? List.of(version) : List.of();
            return response(archive, filename, MediaType.APPLICATION_OCTET_STREAM, null, false, track, current, download);
        }
        if (!"workspace".equals(layout)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "layout 仅支持 flat 或 workspace");
        }
        TargetAdapter target = target(requestedTarget);
        ZipExportArchive archive = new ZipExportArchive(true);
        compileAsset(archive, target, asset, version, null);
        return response(archive, filename, ZIP, target.id(), false,
                published ? List.of(version) : List.of(), current, download);
    }

    public ResponseEntity<StreamingResponseBody> project(ProjectBundleService.Snapshot snapshot, String requestedTarget,
                                                         String server, CurrentUser current, boolean download) {
        TargetAdapter target = target(requestedTarget);
        ZipExportArchive archive = new ZipExportArchive(true);
        Map<String, String> ruleFiles = target.projectRules(snapshot);
        ruleFiles.forEach(archive::text);
        ObjectNode servers = json.createObjectNode();
        boolean hasMcp = false;
        Map<String, LockedAsset> lockedAssets = new LinkedHashMap<>();
        Set<UUID> renderedVersions = snapshot.rules().dto().rules().stream().map(MergedRuleItemDto::sourceVersionId)
                .collect(Collectors.toSet());
        List<AssetVersion> consumed = new ArrayList<>();
        for (var source : snapshot.rules().sources()) {
            if (renderedVersions.contains(source.version().getId())) consumed.add(source.version());
        }
        for (ProjectAsset binding : snapshot.assets()) {
            Asset asset = binding.getAsset();
            AssetVersion version = binding.getVersion();
            String path = compileAsset(archive, target, asset, version, servers);
            lockedAssets.put(asset.getSlug(), new LockedAsset(asset.getId(), asset.getType(), version.getVersionNo(),
                    version.getContentHash(), path));
            consumed.add(version);
            hasMcp |= asset.getType() == Asset.Type.MCP_CONFIG;
        }
        if (hasMcp) archive.text(target.mcpPath(), prettyJson(json.createObjectNode().set("mcpServers", servers)));
        String slug = snapshot.manifest().projectSlug();
        var lock = new BundleLock(1, server, target.id(), slug, snapshot.manifest().generatedAt(),
                lockRules(ruleFiles), lockedAssets);
        archive.text("ai-assets.lock.json", prettyJson(lock));

        boolean oversize = "trae".equals(target.id())
                && snapshot.traeRulesMarkdown().getBytes(StandardCharsets.UTF_8).length > 18_000;
        String filename = slug.replaceAll("[^a-zA-Z0-9_-]", "_") + "-" + target.id() + ".zip";
        return response(archive, filename, ZIP, target.id(), oversize, consumed, current, download);
    }

    private String compileAsset(ZipExportArchive archive, TargetAdapter target, Asset asset, AssetVersion version,
                                ObjectNode mergedServers) {
        return switch (asset.getType()) {
            case SKILL -> {
                String directory = target.skillRoot() + asset.getSlug() + "/";
                archive.text(directory + "SKILL.md", ExportMarkdown.skillFrontmatter(asset, false)
                        + ExportMarkdown.provenance(asset, version) + markdownBody(version));
                addAttachments(archive, version, directory);
                yield directory;
            }
            case RULE -> {
                String path = target.rulePath(asset.getSlug());
                List<RuleItemDto> structured = ruleItems.findByAssetVersionIdOrderBySortOrderAscRuleKeyAsc(version.getId())
                        .stream().map(RuleItemDto::of).toList();
                String markdown = structured.isEmpty() ? markdownBody(version) : RuleMarkdownParser.render(structured);
                List<String> globs = structured.stream().flatMap(item -> item.pathGlobs().stream()).distinct().toList();
                boolean always = structured.isEmpty() || structured.stream().anyMatch(item -> item.pathGlobs().isEmpty());
                archive.text(path, target.ruleText(ExportMarkdown.description(asset), globs, always,
                        ExportMarkdown.provenance(asset, version) + markdown));
                String parent = path.substring(0, path.lastIndexOf('/') + 1);
                addAttachments(archive, version, parent + "files/");
                yield path;
            }
            case DOCUMENT -> {
                String directory = documentRoot(asset);
                archive.text(directory + "README.md", ExportMarkdown.provenance(asset, version) + markdownBody(version));
                addAttachments(archive, version, directory + "files/");
                yield directory;
            }
            case MCP_CONFIG -> {
                String path = target.mcpPath();
                ObjectNode config = mcpConfig(asset, version);
                if (mergedServers == null) archive.text(path, prettyJson(config));
                else mergeServers(mergedServers, (ObjectNode) config.get("mcpServers"));
                addAttachments(archive, version, documentRoot(asset) + "files/");
                yield path;
            }
        };
    }

    private void addAttachments(ZipExportArchive archive, AssetVersion version, String directory) {
        attachments.findByAssetVersionIdOrderByRelativePath(version.getId())
                .forEach(file -> archive.attachment(directory, file));
    }

    private ObjectNode mcpConfig(Asset asset, AssetVersion version) {
        if (version.getBody() != null) {
            try {
                JsonNode config = mcpReader.readTree(version.getBody());
                if (config instanceof ObjectNode object && object.get("mcpServers") instanceof ObjectNode servers) {
                    boolean valid = true;
                    for (var fields = servers.fields(); fields.hasNext(); ) {
                        var server = fields.next();
                        if (server.getKey().isBlank() || !server.getValue().isObject()) {
                            valid = false;
                            break;
                        }
                    }
                    if (valid) return object;
                }
            } catch (JsonProcessingException ignored) {
                // 响应仅提供资产标识和预期结构，避免暴露配置正文。
            }
        }
        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "MCP 配置必须包含有效的 mcpServers JSON 对象：" + asset.getSlug());
    }

    private static void mergeServers(ObjectNode combined, ObjectNode incoming) {
        incoming.fields().forEachRemaining(server -> {
            JsonNode previous = combined.get(server.getKey());
            if (previous != null && !previous.equals(server.getValue())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "多个 MCP 配置定义了同名服务：" + server.getKey());
            }
            combined.set(server.getKey(), server.getValue());
        });
    }

    private static TargetAdapter target(String requested) {
        String name = requested == null ? "trae" : requested.strip().toLowerCase(Locale.ROOT);
        TargetAdapter adapter = TARGETS.get(name);
        if (adapter == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "target 仅支持 trae、claude、cursor 或 generic");
        }
        return adapter;
    }

    private static String markdownBody(AssetVersion version) {
        return version.getBody() == null ? "" : version.getBody();
    }

    private static String documentRoot(Asset asset) {
        return "docs/ai-assets/" + asset.getSlug() + "/";
    }

    private String prettyJson(Object value) {
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(value) + "\n";
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("无法生成导出 JSON", error);
        }
    }

    private ResponseEntity<StreamingResponseBody> response(ZipExportArchive archive, String filename, MediaType type,
                                                           String target, boolean oversize, List<AssetVersion> track,
                                                           CurrentUser current, boolean download) {
        archive.preflight(storage);
        UUID actor = current.user().getId();
        AssetDownload.Channel channel = current.apiToken() ? AssetDownload.Channel.CLI : AssetDownload.Channel.WEB;
        StreamingResponseBody stream = output -> {
            archive.stream(output, storage);
            if (download && !track.isEmpty()) {
                try {
                    assets.recordExportDownloads(track, actor, channel, target);
                } catch (RuntimeException error) {
                    log.warn("ZIP 已写入，下载记录保存失败：{}", filename, error);
                }
            }
        };

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.CONTENT_DISPOSITION, AssetFileController.attachment(filename));
        headers.setContentType(type);
        headers.set("X-Content-Type-Options", "nosniff");
        if (oversize) headers.set("X-Asset-Warning", "rules-size-exceeds-recommended-20kb");
        return new ResponseEntity<>(stream, headers, HttpStatus.OK);
    }

    private static LockedRules lockRules(Map<String, String> files) {
        if (files.size() == 1) {
            var file = files.entrySet().iterator().next();
            return new LockedRules(file.getKey(), AssetService.sha256(file.getValue()), Map.of());
        }
        // Cursor 的合并规则可能同时有多份文件，此时同时记录每个文件和按路径排序的总摘要。
        Map<String, String> hashes = new TreeMap<>();
        files.forEach((path, contents) -> hashes.put(path, AssetService.sha256(contents)));
        String all = hashes.entrySet().stream().map(entry -> entry.getKey() + "\0" + entry.getValue())
                .collect(Collectors.joining("\0"));
        return new LockedRules(hashes.keySet().stream().findFirst().orElse(null), AssetService.sha256(all), hashes);
    }

    private record BundleLock(int schemaVersion, String server, String target, String projectSlug,
                              Instant syncedAt, LockedRules mergedRules, Map<String, LockedAsset> assets) {}
    private record LockedRules(String file, String hash,
                               @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> files) {}
    private record LockedAsset(UUID assetId, Asset.Type type, int versionNo, String contentHash, String installedPath) {}
}
