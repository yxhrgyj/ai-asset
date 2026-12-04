package com.company.aiasset.project;

import com.company.aiasset.asset.Asset;
import com.company.aiasset.asset.AssetDto;
import com.company.aiasset.asset.AssetRepository;
import com.company.aiasset.asset.AssetService;
import com.company.aiasset.asset.AssetVersion;
import com.company.aiasset.asset.AssetVersionRepository;
import com.company.aiasset.audit.AuditLogService;
import com.company.aiasset.rule.ProjectRuleMarkdown;
import com.company.aiasset.rule.RuleMergeService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class ProjectBundleService {
    private final ProjectAssetRepository projectAssets;
    private final ProjectRuleRepository projectRules;
    private final AssetRepository assets;
    private final AssetVersionRepository versions;
    private final RuleMergeService rules;
    private final AuditLogService audit;

    public ProjectBundleService(ProjectAssetRepository projectAssets, ProjectRuleRepository projectRules,
                                AssetRepository assets, AssetVersionRepository versions, RuleMergeService rules,
                                AuditLogService audit) {
        this.projectAssets = projectAssets;
        this.projectRules = projectRules;
        this.assets = assets;
        this.versions = versions;
        this.rules = rules;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<ProjectAssetDto> list(UUID projectId) {
        List<ProjectAsset> bindings = projectAssets.findForProject(projectId);
        Map<UUID, Integer> latest = latestVersions(bindings.stream().map(pa -> pa.getAsset().getId()).toList());
        return bindings.stream().map(pa -> projectAssetDto(pa, latest.get(pa.getAsset().getId()))).toList();
    }

    @Transactional
    public ProjectAssetDto bind(UUID projectId, UUID versionId, UUID actor) {
        AssetVersion version = requireVersion(versionId);
        Asset asset = requireAsset(version.getAssetId(), false);
        requireConsumable(version);
        if (projectAssets.existsByProjectIdAndAssetId(projectId, asset.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "项目已绑定该资产");
        }
        ProjectAsset binding = projectAssets.save(new ProjectAsset(projectId, asset, version, actor));
        audit.append(actor, "PROJECT_ASSET_BIND", "PROJECT", projectId,
                Map.of("assetId", asset.getId(), "assetVersionId", versionId));
        return projectAssetDto(binding, latestVersion(asset.getId()));
    }

    @Transactional
    public void unbind(UUID projectId, UUID versionId) {
        projectAssets.deleteByProjectIdAndVersionId(projectId, versionId);
    }

    @Transactional
    public ProjectAssetDto upgradeAsset(UUID projectId, UUID assetId, UUID requestedVersion, UUID actor) {
        ProjectAsset binding = projectAssets.findByProjectIdAndAssetId(projectId, assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "项目未绑定该资产"));
        requireAsset(assetId, false);
        AssetVersion next = upgradeVersion(assetId, requestedVersion);
        UUID previous = binding.getVersion().getId();
        if (!previous.equals(next.getId())) {
            binding.upgradeTo(next);
            auditUpgrade(projectId, assetId, previous, next.getId(), actor);
        }
        return projectAssetDto(binding, latestVersion(assetId));
    }

    @Transactional
    public ProjectRule upgradeRule(UUID projectId, UUID assetId, UUID requestedVersion, UUID actor) {
        ProjectRule binding = projectRules.findByProjectIdAndAssetId(projectId, assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "项目未绑定该规则"));
        requireAsset(assetId, true);
        AssetVersion next = upgradeVersion(assetId, requestedVersion);
        UUID previous = binding.getAssetVersionId();
        if (!previous.equals(next.getId())) {
            binding.upgradeTo(next.getId());
            auditUpgrade(projectId, assetId, previous, next.getId(), actor);
        }
        return binding;
    }

    public record Snapshot(ProjectManifestDto manifest, RuleMergeService.MergedRulesResult rules,
                           List<ProjectAsset> assets, String traeRulesMarkdown) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot snapshot(Project project) {
        return snapshot(project, false);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProjectManifestDto publishedManifest(Project project) {
        return snapshot(project, true).manifest();
    }

    private Snapshot snapshot(Project project, boolean publishedOnly) {
        RuleMergeService.MergedRulesResult merged = publishedOnly ? rules.mergePublishedRulesForProject(project)
                : rules.mergeRulesForProject(project);
        List<ProjectAsset> bindings = projectAssets.findForProject(project.getId()).stream()
                .filter(binding -> binding.isEnabled() && !binding.getAsset().isArchived()
                        && binding.getVersion().isProjectConsumable()).toList();
        if (publishedOnly) {
            bindings = bindings.stream().filter(binding -> binding.getVersion().getStatus() == AssetVersion.Status.PUBLISHED)
                    .toList();
        }
        Set<UUID> assetIds = new HashSet<>();
        merged.sources().forEach(source -> assetIds.add(source.asset().getId()));
        bindings.forEach(binding -> assetIds.add(binding.getAsset().getId()));
        Map<UUID, Integer> latest = latestVersions(assetIds);
        List<ProjectManifestDto.Entry> ruleEntries = merged.sources().stream()
                .map(source -> entry(source.asset(), source.version(), source.scope(), latest)).toList();
        List<ProjectManifestDto.Entry> assetEntries = bindings.stream()
                .map(binding -> entry(binding.getAsset(), binding.getVersion(), null, latest)).toList();
        String markdown = ProjectRuleMarkdown.render(project.getSlug(), "trae", merged.dto().rules());
        ProjectManifestDto manifest = new ProjectManifestDto(project.getId(), project.getSlug(),
                Arrays.stream(project.getTechStacks()).filter(Objects::nonNull).toList(), Instant.now(),
                AssetService.sha256(markdown), merged.dto().mergedCount(), ruleEntries, assetEntries);
        return new Snapshot(manifest, merged, bindings, markdown);
    }

    private AssetVersion upgradeVersion(UUID assetId, UUID requestedVersion) {
        AssetVersion version = requestedVersion == null ? versions.findLatestPublished(assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "资产没有已发布版本"))
                : requireVersion(requestedVersion);
        if (!assetId.equals(version.getAssetId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "指定版本不属于该资产");
        }
        requireConsumable(version);
        return version;
    }

    private AssetVersion requireVersion(UUID versionId) {
        if (versionId == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少 assetVersionId");
        return versions.findById(versionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产版本不存在"));
    }

    private Asset requireAsset(UUID assetId, boolean rule) {
        Asset asset = assets.findById(assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在"));
        if (asset.isArchived()) throw new ResponseStatusException(HttpStatus.CONFLICT, "资产已归档");
        if ((asset.getType() == Asset.Type.RULE) != rule) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "RULE 请使用项目规则端点，其他类型请使用项目资产端点");
        }
        return asset;
    }

    private void requireConsumable(AssetVersion version) {
        if (!version.isProjectConsumable()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "项目只能选用已发布或已弃用的版本");
        }
    }

    private Integer latestVersion(UUID assetId) {
        return versions.findLatestPublished(assetId).map(AssetVersion::getVersionNo).orElse(null);
    }

    private Map<UUID, Integer> latestVersions(Collection<UUID> assetIds) {
        return assetIds.isEmpty() ? Map.of() : versions.findLatestPublishedForAssets(assetIds).stream()
                .collect(Collectors.toMap(AssetVersion::getAssetId, AssetVersion::getVersionNo));
    }

    private void auditUpgrade(UUID projectId, UUID assetId, UUID previous, UUID next, UUID actor) {
        audit.append(actor, "PROJECT_ASSET_UPGRADE", "PROJECT", projectId,
                Map.of("assetId", assetId, "fromVersionId", previous, "toVersionId", next));
    }

    private static ProjectManifestDto.Entry entry(Asset asset, AssetVersion version, Asset.Scope scope,
                                                  Map<UUID, Integer> latest) {
        Integer latestNo = latest.get(asset.getId());
        return new ProjectManifestDto.Entry(asset.getId(), asset.getType(), asset.getSlug(), scope,
                version.getVersionNo(), latestNo, version.getContentHash(), outdated(version, latestNo));
    }

    private static ProjectAssetDto projectAssetDto(ProjectAsset binding, Integer latestNo) {
        Asset asset = binding.getAsset();
        AssetVersion version = binding.getVersion();
        return new ProjectAssetDto(binding.getId(), binding.getProjectId(), asset.getId(), version.getId(),
                AssetDto.of(asset), version.getVersionNo(), version.getStatus(), latestNo, outdated(version, latestNo),
                binding.isEnabled(), binding.getAddedBy(), binding.getCreatedAt(), binding.getUpdatedAt());
    }

    private static boolean outdated(AssetVersion version, Integer latestNo) {
        return latestNo != null && latestNo > version.getVersionNo();
    }
}
