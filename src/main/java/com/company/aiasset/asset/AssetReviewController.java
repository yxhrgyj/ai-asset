package com.company.aiasset.asset;

import com.company.aiasset.security.CurrentUser;
import com.company.aiasset.security.CurrentUserResolver;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/assets/{id}")
public class AssetReviewController {
    private final AssetService assets;
    private final AssetDiffService diff;
    private final AssetSecurityScanner scanner;

    public AssetReviewController(AssetService assets, AssetDiffService diff, AssetSecurityScanner scanner) {
        this.assets = assets;
        this.diff = diff;
        this.scanner = scanner;
    }

    @PostMapping("/draft/scan")
    public AssetSecurityScanner.Report scan(@PathVariable UUID id, CurrentUser current) {
        return assets.scanDraft(id, current);
    }

    @GetMapping("/security-scan")
    public ResponseEntity<AssetSecurityScanner.Report> scanHistory(@PathVariable UUID id, @RequestParam int versionNo,
                                                                     Authentication authentication) {
        var current = CurrentUserResolver.fromAuthentication(authentication);
        var version = diff.readable(assets.mustFind(id), versionNo, current);
        // A draft is scanned again on demand so changes cannot present a stale preview.
        if (version.getStatus() != AssetVersion.Status.PUBLISHED) return ResponseEntity.noContent().build();
        var report = scanner.latest(version.getId());
        return report == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(report);
    }

    @GetMapping("/diff")
    public AssetDiffService.Diff compare(@PathVariable UUID id, @RequestParam int fromVersion,
                                         @RequestParam int toVersion, Authentication authentication) {
        return diff.compare(id, fromVersion, toVersion, CurrentUserResolver.fromAuthentication(authentication));
    }

}
