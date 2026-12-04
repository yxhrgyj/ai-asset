package com.company.aiasset.project;

import com.company.aiasset.asset.AssetDto;
import com.company.aiasset.asset.AssetVersion;

import java.time.Instant;
import java.util.UUID;

public record ProjectAssetDto(UUID id, UUID projectId, UUID assetId, UUID assetVersionId,
                              AssetDto.Summary asset, int versionNo, AssetVersion.Status status,
                              Integer latestVersionNo, boolean outdated, boolean enabled,
                              UUID addedBy, Instant createdAt, Instant updatedAt) {}
