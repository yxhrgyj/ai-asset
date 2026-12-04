package com.company.aiasset.rule;

import com.company.aiasset.asset.Asset;
import com.company.aiasset.asset.AssetRepository;
import com.company.aiasset.asset.AssetVersion;
import com.company.aiasset.asset.AssetVersionRepository;
import com.company.aiasset.project.MergedRuleItemDto;
import com.company.aiasset.project.MergedRulesDto;
import com.company.aiasset.project.Project;
import com.company.aiasset.project.ProjectRule;
import com.company.aiasset.project.ProjectRuleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

@Service
public class RuleMergeService {
    private static final Comparator<MergedRuleItemDto> DISPLAY_ORDER = Comparator
            .comparing(MergedRuleItemDto::level).thenComparing(MergedRuleItemDto::sourceScope)
            .thenComparingInt(MergedRuleItemDto::sortOrder).thenComparing(MergedRuleItemDto::sourceAssetSlug)
            .thenComparing(MergedRuleItemDto::ruleKey);

    private final AssetRepository assets;
    private final AssetVersionRepository versions;
    private final RuleItemRepository items;
    private final ProjectRuleRepository projectRules;

    public RuleMergeService(AssetRepository assets, AssetVersionRepository versions,
                            RuleItemRepository items, ProjectRuleRepository projectRules) {
        this.assets = assets;
        this.versions = versions;
        this.items = items;
        this.projectRules = projectRules;
    }

    public record Source(Asset.Scope scope, Asset asset, AssetVersion version) {}

    public record MergedRulesResult(MergedRulesDto dto, List<Source> sources) {
        public List<AssetVersion> usedVersions() {
            Set<UUID> included = dto.rules().stream().map(MergedRuleItemDto::sourceVersionId).collect(Collectors.toSet());
            return sources.stream().map(Source::version).filter(version -> included.contains(version.getId()))
                    .distinct().toList();
        }
    }

    @Transactional(readOnly = true)
    public MergedRulesResult mergeRulesForProject(Project project) {
        return mergeRulesForProject(project, false);
    }

    @Transactional(readOnly = true)
    public MergedRulesResult mergePublishedRulesForProject(Project project) {
        return mergeRulesForProject(project, true);
    }

    private MergedRulesResult mergeRulesForProject(Project project, boolean publishedOnly) {
        List<Source> sources = new ArrayList<>(collectPublished(Asset.Scope.ORGANIZATION, asset -> true));
        sources.addAll(collectTechStackRules(project.getTechStacks()));
        sources.addAll(collectProjectRules(project.getId(), publishedOnly));
        sources.sort(Comparator.comparing(Source::scope).thenComparing(source -> source.asset().getSlug()));

        List<UUID> versionIds = sources.stream().map(source -> source.version().getId()).distinct().toList();
        Map<UUID, List<RuleItem>> byVersion = versionIds.isEmpty() ? Map.of()
                : items.findByAssetVersionIds(versionIds).stream()
                        .collect(Collectors.groupingBy(RuleItem::getAssetVersionId));

        Map<String, MergedRuleItemDto> merged = new HashMap<>();
        Map<Asset.Scope, Integer> counts = new EnumMap<>(Asset.Scope.class);
        for (Source source : sources) {
            for (RuleItem item : byVersion.getOrDefault(source.version().getId(), List.of())) {
                counts.merge(source.scope(), 1, Integer::sum);
                MergedRuleItemDto previous = merged.get(item.getRuleKey());
                merged.put(item.getRuleKey(), withSource(item, source, previous));
            }
        }
        List<MergedRuleItemDto> rules = merged.values().stream().sorted(DISPLAY_ORDER).toList();
        return new MergedRulesResult(new MergedRulesDto(rules,
                counts.getOrDefault(Asset.Scope.ORGANIZATION, 0),
                counts.getOrDefault(Asset.Scope.TECH_STACK, 0),
                counts.getOrDefault(Asset.Scope.PROJECT, 0), rules.size()), List.copyOf(sources));
    }

    private List<Source> collectTechStackRules(String[] techStacks) {
        if (techStacks == null || techStacks.length == 0) return List.of();
        Set<String> projectTechSet = Arrays.stream(techStacks).filter(Objects::nonNull)
                .map(RuleMergeService::normalize).filter(stack -> !stack.isEmpty()).collect(Collectors.toSet());
        if (projectTechSet.isEmpty()) return List.of();
        return collectPublished(Asset.Scope.TECH_STACK, asset -> projectTechSet.contains(normalize(asset.getTechStack()))
                || Arrays.stream(asset.getTags()).map(RuleMergeService::normalize).anyMatch(projectTechSet::contains));
    }

    private List<Source> collectPublished(Asset.Scope scope, Predicate<Asset> matches) {
        Map<UUID, Asset> candidates = assets.findByTypeAndScopeAndArchivedFalse(Asset.Type.RULE, scope).stream()
                .filter(matches).collect(Collectors.toMap(Asset::getId, Function.identity()));
        if (candidates.isEmpty()) return List.of();
        return versions.findLatestPublishedForAssets(candidates.keySet()).stream()
                .map(version -> new Source(scope, candidates.get(version.getAssetId()), version)).toList();
    }

    private List<Source> collectProjectRules(UUID projectId, boolean publishedOnly) {
        List<ProjectRule> bindings = projectRules.findByProjectIdOrderByCreatedAt(projectId).stream()
                .filter(binding -> Boolean.TRUE.equals(binding.getEnabled())).toList();
        if (bindings.isEmpty()) return List.of();
        Map<UUID, AssetVersion> pinned = versions.findAllById(bindings.stream()
                        .map(ProjectRule::getAssetVersionId).toList()).stream()
                .filter(AssetVersion::isProjectConsumable)
                .filter(version -> !publishedOnly || version.getStatus() == AssetVersion.Status.PUBLISHED)
                .collect(Collectors.toMap(AssetVersion::getId, Function.identity()));
        Map<UUID, Asset> candidates = assets.findAllById(bindings.stream().map(ProjectRule::getAssetId).toList())
                .stream().filter(asset -> !asset.isArchived() && asset.getType() == Asset.Type.RULE)
                .collect(Collectors.toMap(Asset::getId, Function.identity()));

        List<Source> sources = new ArrayList<>();
        for (ProjectRule binding : bindings) {
            Asset asset = candidates.get(binding.getAssetId());
            AssetVersion version = pinned.get(binding.getAssetVersionId());
            if (asset != null && version != null && version.getAssetId().equals(asset.getId())) {
                sources.add(new Source(Asset.Scope.PROJECT, asset, version));
            }
        }
        return sources;
    }

    private static MergedRuleItemDto withSource(RuleItem entity, Source source, MergedRuleItemDto previous) {
        EnumSet<Asset.Scope> overridden = EnumSet.noneOf(Asset.Scope.class);
        if (previous != null) {
            overridden.addAll(previous.overriddenScopes());
            if (previous.sourceScope() != source.scope()) overridden.add(previous.sourceScope());
        }
        RuleItemDto item = RuleItemDto.of(entity);
        return new MergedRuleItemDto(item.ruleKey(), item.title(), item.body(), item.level(), item.pathGlobs(),
                item.sortOrder(), source.scope(), source.asset().getId(), source.asset().getSlug(),
                source.asset().getName(), source.version().getId(), source.version().getVersionNo(),
                List.copyOf(overridden));
    }

    private static String normalize(String stack) {
        return stack == null ? "" : stack.strip().toLowerCase(Locale.ROOT);
    }

    public String exportToMarkdown(MergedRulesResult result) {
        MergedRulesDto dto = result.dto();
        StringBuilder md = new StringBuilder("# 合并后的规则\n\n");
        md.append("规则统计：\n");
        md.append("- 组织级规则：").append(dto.orgCount()).append(" 条\n");
        md.append("- 技术栈级规则：").append(dto.techStackCount()).append(" 条\n");
        md.append("- 项目级规则：").append(dto.projectCount()).append(" 条\n");
        md.append("- **合并后规则：").append(dto.mergedCount()).append(" 条**\n\n");
        md.append("---\n\n");

        for (MergedRuleItemDto rule : dto.rules()) {
            md.append("## ").append(rule.title()).append("\n\n");
            md.append("**规则键：** `").append(rule.ruleKey()).append("`\n\n");
            md.append("**级别：** ").append(rule.level()).append("\n\n");
            if (!rule.pathGlobs().isEmpty()) {
                md.append("**适用路径：**\n");
                for (String glob : rule.pathGlobs()) md.append("- `").append(glob).append("`\n");
                md.append("\n");
            }
            md.append("**规则内容：**\n\n").append(rule.body()).append("\n\n---\n\n");
        }
        return md.toString();
    }
}
