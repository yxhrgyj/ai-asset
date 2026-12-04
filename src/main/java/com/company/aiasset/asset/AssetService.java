package com.company.aiasset.asset;

import com.company.aiasset.audit.AuditLogService;
import com.company.aiasset.project.ProjectAssetRepository;
import com.company.aiasset.rule.RuleItem;
import com.company.aiasset.rule.RuleItemRepository;
import com.company.aiasset.security.CurrentUser;
import com.company.aiasset.user.User;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 资产的写操作。读操作简单，直接在控制器里用仓库。
 *
 * 权限模型（v1 从简）：作者及以上可建资产；改与发布限本人或管理员。
 * 作者直接发布自己的草稿，管理员可代为发布。
 */
@Service
public class AssetService {

    private final AssetRepository assets;
    private final AssetVersionRepository versions;
    private final AssetDownloadRepository downloads;
    private final AssetFileRepository files;
    private final RuleItemRepository ruleItems;
    private final ProjectAssetRepository projectAssets;
    private final AuditLogService audit;
    private final AssetSecurityScanner scanner;

    public AssetService(AssetRepository assets, AssetVersionRepository versions,
                        AssetDownloadRepository downloads, AssetFileRepository files,
                        RuleItemRepository ruleItems, ProjectAssetRepository projectAssets, AuditLogService audit,
                        AssetSecurityScanner scanner) {
        this.assets = assets;
        this.versions = versions;
        this.downloads = downloads;
        this.files = files;
        this.ruleItems = ruleItems;
        this.projectAssets = projectAssets;
        this.audit = audit;
        this.scanner = scanner;
    }

    public record CreateRequest(Asset.Type type,
                                String name,
                                String slug,
                                String summary,
                                String category,
                                String[] tags,
                                Asset.Scope scope,
                                String techStack,
                                String[] compatibleTools,
                                String[] recommendedModels,
                                String usageExample) {
        public CreateRequest(Asset.Type type, String name, String slug, String summary, String category,
                             String[] tags, Asset.Scope scope, String techStack) {
            this(type, name, slug, summary, category, tags, scope, techStack, null, null, null);
        }
    }

    @Transactional
    public Asset create(CreateRequest req, CurrentUser current) {
        requireAuthor(current);

        Asset a = new Asset();
        a.setType(require(req.type(), "type"));
        a.setName(requireText(req.name(), "name"));
        a.setSlug(normalizeSlug(req.slug(), req.name()));
        a.setSummary(req.summary());
        a.setCategory(req.category());
        a.setTags(req.tags());
        a.setScope(req.scope() == null ? Asset.Scope.ORGANIZATION : req.scope());
        a.setTechStack(req.techStack());
        a.setOwnerUserId(current.user().getId());
        applyToolMetadata(a, req);

        // assets_tech_stack_pairing 在数据库层也会拦，但报错信息不友好。
        if ((a.getScope() == Asset.Scope.TECH_STACK) != (a.getTechStack() != null && !a.getTechStack().isBlank())) {
            throw bad("scope=TECH_STACK 必须填 techStack，其他范围不能填");
        }
        if (assets.existsBySlug(a.getSlug())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "标识已被占用：" + a.getSlug());
        }

        assets.save(a);

        // 建资产即建第 1 版草稿，避免出现没有任何版本的空资产。
        AssetVersion v = new AssetVersion();
        v.setAssetId(a.getId());
        v.setVersionNo(1);
        v.setStatus(AssetVersion.Status.DRAFT);
        v.setCreatedBy(current.user().getId());
        versions.save(v);
        audit.append(current.user().getId(), "ASSET_CREATE", "ASSET", a.getId(),
                Map.of("assetVersionId", v.getId(), "type", a.getType()));

        return a;
    }

    @Transactional
    public Asset updateMeta(UUID assetId, CreateRequest req, CurrentUser current) {
        Asset a = findForUpdate(assetId);
        requireOwnerOrAdmin(a, current);

        if (req.name() != null)     a.setName(requireText(req.name(), "name"));
        if (req.summary() != null)  a.setSummary(req.summary());
        if (req.category() != null) a.setCategory(req.category());
        if (req.tags() != null)     a.setTags(req.tags());
        if (req.type() == Asset.Type.RULE && a.getType() != Asset.Type.RULE
                && projectAssets.existsByAssetId(assetId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请先解除项目的套件绑定，再将资产改为 RULE");
        }
        if (req.type() != null)     a.setType(req.type());
        if (req.scope() != null) {
            a.setScope(req.scope());
            a.setTechStack(req.scope() == Asset.Scope.TECH_STACK ? req.techStack() : null);
        }
        applyToolMetadata(a, req);
        // slug 不允许改：已经发出去的链接会失效。要换标识就新建资产。
        return a;
    }

    /** 编辑草稿正文。已发布版本改不动（数据库触发器会拒绝），所以先查状态给出可读的错误。 */
    @Transactional
    public AssetVersion saveDraft(UUID assetId, String body, String changelog, CurrentUser current) {
        Asset a = findForUpdate(assetId);
        requireOwnerOrAdmin(a, current);

        AssetVersion v = versions.findOpenVersion(assetId)
                .orElseThrow(() -> bad("当前没有可编辑的草稿，请先基于已发布版本创建新版本"));
        if (v.getStatus() != AssetVersion.Status.DRAFT) {
            throw bad("版本处于 " + v.getStatus() + " 状态，不能直接编辑");
        }
        v.setBody(body);
        if (changelog != null) {
            v.setChangelog(changelog);
        }
        return v;
    }

    /**
     * 发布当前草稿。content_hash 覆盖正文、附件清单和结构化规则，
     * asset_versions_published_needs_hash 要求它非空。
     */
    @Transactional(noRollbackFor = AssetSecurityScanner.Blocked.class)
    public AssetVersion publish(UUID assetId, CurrentUser current) {
        Asset a = findForUpdate(assetId);
        requireOwnerOrAdmin(a, current);
        if (a.isArchived()) throw bad("请先恢复归档资产，再发布新版本");

        AssetVersion v = versions.findOpenVersion(assetId)
                .orElseThrow(() -> bad("没有待发布的草稿"));
        List<AssetFile> attachments = files.findByAssetVersionIdOrderByRelativePath(v.getId());
        List<RuleItem> rules = ruleItems.findByAssetVersionIdOrderBySortOrderAscRuleKeyAsc(v.getId());
        boolean hasRules = a.getType() == Asset.Type.RULE && !rules.isEmpty();
        if ((v.getBody() == null || v.getBody().isBlank()) && attachments.isEmpty() && !hasRules) {
            throw bad("请先保存正文或上传附件，再发布资产");
        }
        scanner.record(v, scanner.scan(v, rules, attachments), current, true);
        v.setStatus(AssetVersion.Status.PUBLISHED);
        StringBuilder content = new StringBuilder(v.getBody() == null ? "" : v.getBody());
        for (AssetFile file : attachments) {
            content.append('\0').append(file.getRelativePath()).append('\0').append(file.getContentHash());
        }
        if (!rules.isEmpty()) {
            content.append('\0').append("rule_items").append('\0').append(rules.size());
            for (RuleItem rule : rules) {
                String[] globs = rule.getPathGlobs() == null ? new String[0] : rule.getPathGlobs();
                content.append('\0').append(rule.getRuleKey()).append('\0').append(rule.getLevel())
                        .append('\0').append(rule.getTitle()).append('\0').append(rule.getBody())
                        .append('\0').append(rule.getSortOrder()).append('\0').append(globs.length);
                for (String glob : globs) content.append('\0').append(glob == null ? "" : glob);
            }
        }
        v.setContentHash(sha256(content.toString()));
        v.setPublishedAt(Instant.now());
        versions.flush();
        audit.append(current.user().getId(), "ASSET_PUBLISH", "ASSET", assetId,
                Map.of("assetVersionId", v.getId(), "versionNo", v.getVersionNo(), "contentHash", v.getContentHash()));
        return v;
    }

    @Transactional
    public AssetSecurityScanner.Report scanDraft(UUID assetId, CurrentUser current) {
        requireOwnerOrAdmin(findForUpdate(assetId), current);
        AssetVersion draft = versions.findOpenVersion(assetId).orElseThrow(() -> bad("没有可扫描的草稿"));
        var report = scanner.scan(draft, ruleItems.findByAssetVersionIdOrderBySortOrderAscRuleKeyAsc(draft.getId()),
                files.findByAssetVersionIdOrderByRelativePath(draft.getId()));
        scanner.record(draft, report, current, false);
        return report;
    }

    /**
     * 基于最新已发布版本开一个新草稿。
     * asset_versions_single_open_uk 保证同时只能有一个开放版本，先查再插避免撞唯一索引。
     */
    @Transactional
    public AssetVersion newDraft(UUID assetId, CurrentUser current) {
        Asset a = findForUpdate(assetId);
        requireOwnerOrAdmin(a, current);

        if (versions.findOpenVersion(assetId).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已有一个未发布的草稿");
        }
        AssetVersion latest = versions.findLatestPublished(assetId)
                .orElseThrow(() -> bad("尚无已发布版本"));

        AssetVersion v = new AssetVersion();
        v.setAssetId(assetId);
        v.setVersionNo(versions.maxVersionNo(assetId) + 1);
        v.setStatus(AssetVersion.Status.DRAFT);
        v.setBody(latest.getBody());
        v.setCreatedBy(current.user().getId());
        versions.saveAndFlush(v);
        for (AssetFile original : files.findByAssetVersionIdOrderByRelativePath(latest.getId())) {
            AssetFile copy = new AssetFile();
            copy.setAssetVersionId(v.getId());
            copy.setRelativePath(original.getRelativePath());
            copy.setSizeBytes(original.getSizeBytes());
            copy.setContentHash(original.getContentHash());
            copy.setStorageKey(original.getStorageKey());
            copy.setTextContent(original.getTextContent());
            copy.setMimeType(original.getMimeType());
            files.save(copy);
        }
        ruleItems.saveAll(ruleItems.findByAssetVersionIdOrderBySortOrderAscRuleKeyAsc(latest.getId())
                .stream().map(item -> item.copyTo(v.getId())).toList());
        return v;
    }

    /** 归档而非删除：已被下载引用的资产物理删除会让追溯断链。 */
    @Transactional
    public void archive(UUID assetId, boolean archived, CurrentUser current) {
        Asset a = findForUpdate(assetId);
        requireOwnerOrAdmin(a, current);
        if (a.isArchived() == archived) return;
        a.setArchived(archived);
        audit.append(current.user().getId(), archived ? "ASSET_ARCHIVE" : "ASSET_RESTORE",
                "ASSET", assetId, Map.of());
    }

    /** 兼容网页在成功取用后主动提交下载记录的接口。 */
    @Transactional
    public void recordDownload(UUID assetId, UUID versionId, CurrentUser current) {
        Asset a = mustFind(assetId);
        AssetVersion version = versionId == null
                ? versions.findLatestPublished(assetId).orElseThrow(() -> bad("没有可下载的已发布版本"))
                : versions.findById(versionId).orElseThrow(() -> bad("版本不存在"));
        requireReadableVersion(a, version, current);
        if (a.isArchived() || version.getStatus() != AssetVersion.Status.PUBLISHED) return;
        addDownload(version, current.user().getId(), AssetDownload.Channel.WEB, null);
    }

    @Transactional
    public void recordExportDownloads(List<AssetVersion> exported, UUID actor, AssetDownload.Channel channel,
                                      String targetTool) {
        var recorded = new HashSet<UUID>();
        // 多项目套件可能共享资产，保持加锁顺序一致。
        List<AssetVersion> ordered = exported.stream().filter(AssetVersion::isProjectConsumable)
                .sorted(Comparator.comparing(AssetVersion::getAssetId).thenComparingInt(AssetVersion::getVersionNo))
                .toList();
        for (AssetVersion version : ordered) {
            if (recorded.add(version.getId())) addDownload(version, actor, channel, targetTool);
        }
    }

    private void addDownload(AssetVersion version, UUID actor, AssetDownload.Channel channel, String targetTool) {
        if (assets.incrementDownloadCount(version.getAssetId()) == 0) return;
        AssetDownload record = new AssetDownload();
        record.setAssetId(version.getAssetId());
        record.setVersionId(version.getId());
        record.setUserId(actor);
        record.setChannel(channel);
        record.setTargetTool(targetTool);
        downloads.save(record);
    }

    public Asset mustFind(UUID assetId) {
        return assets.findById(assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在"));
    }

    Asset findForUpdate(UUID assetId) {
        return assets.findByIdForUpdate(assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在"));
    }

    public List<AssetVersion> versionsOf(UUID assetId) {
        return versions.findByAssetIdOrderByVersionNoDesc(assetId);
    }

    record DisplayVersions(AssetVersion shown, List<AssetVersion> visible, boolean canEdit) {}

    DisplayVersions displayVersions(Asset asset, Integer versionNo, CurrentUser current) {
        boolean canEdit = canEdit(asset, current);
        if (!canEdit && asset.isArchived()) {
            if (current.apiToken()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "资产不存在");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "资产已归档");
        }
        List<AssetVersion> visible = versionsOf(asset.getId());
        if (current.apiToken()) {
            visible = visible.stream().filter(v -> canReadPatVersion(v, current, canEdit)).toList();
        } else if (!canEdit) {
            visible = visible.stream().filter(v -> v.getStatus() == AssetVersion.Status.PUBLISHED).toList();
        }
        AssetVersion latest = visible.isEmpty() ? null : visible.getFirst();
        AssetVersion shown = versionNo == null
                ? visible.stream().filter(v -> v.getStatus() == AssetVersion.Status.DRAFT).findFirst().orElse(latest)
                : visible.stream().filter(v -> v.getVersionNo() == versionNo).findFirst()
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "版本不存在"));
        if (!canEdit && shown == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有可读取的版本");
        }
        return new DisplayVersions(shown, visible, canEdit);
    }

    void requireReadableVersion(Asset asset, AssetVersion version, CurrentUser current) {
        if (!version.getAssetId().equals(asset.getId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "版本不存在");
        }
        if (current.apiToken()) {
            if (!asset.isArchived() && canReadPatVersion(version, current, canEdit(asset, current))) return;
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有可读取的版本");
        }
        if (asset.isArchived() || version.getStatus() != AssetVersion.Status.PUBLISHED) {
            requireOwnerOrAdmin(asset, current);
        }
    }

    private boolean canEdit(Asset asset, CurrentUser current) {
        return current.canAuthor() && (!current.apiToken() || !asset.isArchived())
                && (asset.getOwnerUserId().equals(current.user().getId()) || current.hasRole(User.Role.ADMIN));
    }

    private static boolean canReadPatVersion(AssetVersion version, CurrentUser current, boolean canEdit) {
        return switch (version.getStatus()) {
            case PUBLISHED -> canEdit || current.canReadPublishedAssets();
            case DRAFT -> canEdit;
            default -> false;
        };
    }

    void requireOwnerOrAdmin(Asset a, CurrentUser current) {
        requireAuthor(current);
        boolean owner = a.getOwnerUserId().equals(current.user().getId());
        if (!owner && current.user().getRole() != User.Role.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只有资产负责人或管理员可以修改");
        }
    }

    private void requireAuthor(CurrentUser current) {
        if (!current.canAuthor()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前角色没有编辑权限");
        }
    }

    /**
     * slug 只保留小写字母数字与连字符。中文名转不出有意义的 slug，
     * 这种情况下要求显式提供；自动生成会得到一串空值。
     */
    private String normalizeSlug(String slug, String name) {
        String source = (slug == null || slug.isBlank()) ? name : slug;
        String s = source == null ? "" : source.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-+)|(-+$)", "");
        if (s.isEmpty()) {
            throw bad("请提供 slug：名称不含可用于生成标识的字母数字");
        }
        return s.length() > 80 ? s.substring(0, 80) : s;
    }

    public static String sha256(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void applyToolMetadata(Asset asset, CreateRequest request) {
        if (request.compatibleTools() != null) asset.setCompatibleTools(cleanValues(request.compatibleTools()));
        if (request.recommendedModels() != null) asset.setRecommendedModels(cleanValues(request.recommendedModels()));
        if (request.usageExample() != null) asset.setUsageExample(request.usageExample());
    }

    private static String[] cleanValues(String[] values) {
        return Arrays.stream(values).filter(Objects::nonNull).map(String::strip)
                .filter(value -> !value.isEmpty()).distinct().toArray(String[]::new);
    }

    private static <T> T require(T value, String field) {
        if (value == null) {
            throw bad("缺少必填字段：" + field);
        }
        return value;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw bad("缺少必填字段：" + field);
        }
        return value.trim();
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
