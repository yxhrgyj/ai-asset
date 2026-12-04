package com.company.aiasset.asset;

import com.company.aiasset.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.util.UUID;

@RestController
@RequestMapping("/api/assets/{assetId}")
public class AssetExportController {
    private final AssetService assets;
    private final AssetExportCompiler compiler;

    public AssetExportController(AssetService assets, AssetExportCompiler compiler) {
        this.assets = assets;
        this.compiler = compiler;
    }

    @GetMapping("/export")
    public ResponseEntity<StreamingResponseBody> export(@PathVariable UUID assetId,
                                                        @RequestParam(required = false) Integer versionNo,
                                                        @RequestParam(defaultValue = "flat") String layout,
                                                        @RequestParam(required = false) String target,
                                                        CurrentUser current, HttpServletRequest request) {
        Asset asset = assets.mustFind(assetId);
        AssetVersion version = assets.versionsOf(assetId).stream()
                .filter(v -> versionNo == null ? v.getStatus() == AssetVersion.Status.PUBLISHED
                        : v.getVersionNo() == versionNo)
                .findFirst().orElseThrow(() -> versionNo == null
                        ? new ResponseStatusException(HttpStatus.CONFLICT, "尚无已发布版本可导出")
                        : new ResponseStatusException(HttpStatus.NOT_FOUND, "版本不存在"));
        if (current.apiToken() && version.getStatus() != AssetVersion.Status.PUBLISHED) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有可导出的已发布版本");
        }
        assets.requireReadableVersion(asset, version, current);
        return compiler.asset(asset, version, layout, target, current, HttpMethod.GET.matches(request.getMethod()));
    }
}
