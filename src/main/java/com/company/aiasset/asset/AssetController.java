package com.company.aiasset.asset;

import com.company.aiasset.security.CurrentUser;
import com.company.aiasset.user.User;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/assets")
public class AssetController {
    @ExceptionHandler(AssetSecurityScanner.Blocked.class)
    public ResponseEntity<Map<String, Object>> blocked(AssetSecurityScanner.Blocked error) {
        return ResponseEntity.unprocessableEntity().body(Map.of("message", error.getMessage(),
                "result", error.report().result(), "findings", error.report().findings()));
    }


    private final AssetService service;
    private final AssetRepository assets;
    private final AssetVersionRepository versions;
    private final AssetFileRepository files;

    public AssetController(AssetService service,
                          AssetRepository assets,
                          AssetVersionRepository versions,
                          AssetFileRepository files) {
        this.service = service;
        this.assets = assets;
        this.versions = versions;
        this.files = files;
    }

    /**
     * 列表与搜索同一端点：前端只有一个列表页，带不带 q 都走这里。
     * 空字符串按"不搜索"处理，否则 trigram 相似度对空串无意义。
     */
    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) @Size(max = 100) String q,
                                    @RequestParam(required = false) Asset.Type type,
                                    @RequestParam(required = false) Asset.Scope scope,
                                    @RequestParam(required = false) String tag,
                                    @RequestParam(required = false) @Size(max = 80) String slug,
                                    @RequestParam(required = false) @Size(max = 100) String techStack,
                                    @RequestParam(required = false, defaultValue = "false") Boolean archived,
                                    @RequestParam(defaultValue = "false") boolean publishedOnly,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "20") int size,
                                    CurrentUser current) {
        PageRequest paging = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        String typeName = type == null ? null : type.name();
        String scopeName = scope == null ? null : scope.name();
        String query = blankToNull(q);
        String label = blankToNull(tag);
        Page<Asset> found;
        if ((current.apiToken() || publishedOnly) && archived) {
            found = Page.empty(paging);
        } else {
            boolean allAssets = !current.apiToken() || (current.canAuthor() && current.hasRole(User.Role.ADMIN));
            UUID ownedAssets = current.apiToken() && current.canAuthor() ? current.user().getId() : null;
            found = assets.search(query, typeName, scopeName, label, blankToNull(slug), blankToNull(techStack), archived,
                    allAssets, ownedAssets, current.canReadPublishedAssets(), publishedOnly, paging);
        }

        Map<String, Object> result = new LinkedHashMap<>(Map.of(
                "items", found.getContent().stream().map(AssetDto::of).toList(),
                "total", found.getTotalElements(),
                "page", found.getNumber(),
                "size", found.getSize()));
        if (publishedOnly) {
            List<UUID> ids = found.getContent().stream().map(Asset::getId).toList();
            result.put("latestVersionNos", ids.isEmpty() ? Map.of() : versions.findLatestPublishedForAssets(ids).stream()
                    .collect(Collectors.toMap(AssetVersion::getAssetId, AssetVersion::getVersionNo)));
        }
        return result;
    }

    /**
     * 作者和管理员默认查看当前草稿；其他用户只能查看已发布版本。
     */
    @GetMapping("/{id}")
    public AssetDto.Detail detail(@PathVariable UUID id,
                                  @RequestParam(required = false) Integer versionNo,
                                  CurrentUser current) {
        Asset a = service.mustFind(id);
        AssetService.DisplayVersions display = service.displayVersions(a, versionNo, current);
        AssetVersion shown = display.shown();

        return new AssetDto.Detail(
                AssetDto.of(a),
                shown == null ? null : AssetDto.of(shown),
                shown == null ? null : shown.getBody(),
                display.visible().stream().map(AssetDto::of).toList(),
                shown == null ? List.of()
                        : files.findByAssetVersionIdOrderByRelativePath(shown.getId())
                               .stream().map(AssetDto::of).toList(),
                display.canEdit());
    }

    @PostMapping
    public ResponseEntity<AssetDto.Summary> create(@RequestBody AssetService.CreateRequest req,
                                                   CurrentUser current) {
        Asset a = service.create(req, current);
        return ResponseEntity.status(201).body(AssetDto.of(a));
    }

    @PatchMapping("/{id}")
    public AssetDto.Summary updateMeta(@PathVariable UUID id,
                                       @RequestBody AssetService.CreateRequest req,
                                       CurrentUser current) {
        return AssetDto.of(service.updateMeta(id, req, current));
    }

    public record DraftRequest(String body, String changelog) {}

    @PutMapping("/{id}/draft")
    public AssetDto.VersionInfo saveDraft(@PathVariable UUID id,
                                          @RequestBody DraftRequest req,
                                          CurrentUser current) {
        return AssetDto.of(service.saveDraft(id, req.body(), req.changelog(), current));
    }

    @PostMapping("/{id}/versions")
    public ResponseEntity<AssetDto.VersionInfo> newDraft(@PathVariable UUID id, CurrentUser current) {
        return ResponseEntity.status(201).body(AssetDto.of(service.newDraft(id, current)));
    }

    @PostMapping("/{id}/publish")
    public AssetDto.VersionInfo publish(@PathVariable UUID id, CurrentUser current) {
        return AssetDto.of(service.publish(id, current));
    }

    @PostMapping("/{id}/archive")
    public ResponseEntity<Void> archive(@PathVariable UUID id,
                                        @RequestParam(defaultValue = "true") boolean archived,
                                        CurrentUser current) {
        service.archive(id, archived, current);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/download")
    public ResponseEntity<Void> recordDownload(@PathVariable UUID id,
                                               @RequestParam(required = false) UUID versionId,
                                               CurrentUser current) {
        service.recordDownload(id, versionId, current);
        return ResponseEntity.noContent().build();
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
