package com.company.aiasset.project;

import com.company.aiasset.asset.Asset;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ProjectManifestDto(UUID projectId, String projectSlug, List<String> techStacks, Instant generatedAt,
                                 String mergedRulesHash, int mergedRulesCount,
                                 List<Entry> rules, List<Entry> assets) {
    public record Entry(UUID assetId, Asset.Type type, String slug, Asset.Scope scope,
                        int versionNo, Integer latestVersionNo, String contentHash, boolean outdated) {}
}
