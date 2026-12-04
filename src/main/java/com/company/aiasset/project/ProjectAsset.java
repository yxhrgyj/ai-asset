package com.company.aiasset.project;

import com.company.aiasset.asset.Asset;
import com.company.aiasset.asset.AssetVersion;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "project_assets")
public class ProjectAsset {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "project_id", nullable = false, updatable = false)
    private UUID projectId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "asset_id", updatable = false)
    private Asset asset;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "asset_version_id")
    private AssetVersion version;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "added_by", nullable = false, updatable = false)
    private UUID addedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = createdAt;

    protected ProjectAsset() {}

    ProjectAsset(UUID projectId, Asset asset, AssetVersion version, UUID addedBy) {
        this.projectId = projectId;
        this.asset = asset;
        this.version = version;
        this.addedBy = addedBy;
    }

    public UUID getId() { return id; }
    public UUID getProjectId() { return projectId; }
    public Asset getAsset() { return asset; }
    public AssetVersion getVersion() { return version; }
    public boolean isEnabled() { return enabled; }
    public UUID getAddedBy() { return addedBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    void upgradeTo(AssetVersion version) {
        this.version = version;
        this.updatedAt = Instant.now();
    }
}
