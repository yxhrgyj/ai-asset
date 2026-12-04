package com.company.aiasset.project;

import com.company.aiasset.asset.Asset;
import com.company.aiasset.asset.AssetExportCompiler;
import com.company.aiasset.asset.AssetRepository;
import com.company.aiasset.asset.AssetVersion;
import com.company.aiasset.asset.AssetVersionRepository;
import com.company.aiasset.audit.AuditLogService;
import com.company.aiasset.security.AuthUtil;
import com.company.aiasset.security.CurrentUser;
import com.company.aiasset.rule.RuleMergeService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 项目管理 API
 */
@RestController
@RequestMapping("/api/projects")
public class ProjectController {

    private final ProjectRepository projectRepository;
    private final ProjectRuleRepository projectRuleRepository;
    private final RuleMergeService ruleMergeService;
    private final AuthUtil authUtil;
    private final AssetVersionRepository assetVersionRepository;
    private final AssetRepository assets;
    private final ProjectBundleService bundles;
    private final AuditLogService audit;
    private final AssetExportCompiler exports;

    public ProjectController(
            ProjectRepository projectRepository,
            ProjectRuleRepository projectRuleRepository,
            RuleMergeService ruleMergeService,
            AuthUtil authUtil,
            AssetVersionRepository assetVersionRepository,
            AssetRepository assets,
            ProjectBundleService bundles,
            AuditLogService audit,
            AssetExportCompiler exports
    ) {
        this.projectRepository = projectRepository;
        this.projectRuleRepository = projectRuleRepository;
        this.ruleMergeService = ruleMergeService;
        this.authUtil = authUtil;
        this.assetVersionRepository = assetVersionRepository;
        this.assets = assets;
        this.bundles = bundles;
        this.audit = audit;
        this.exports = exports;
    }

    /**
     * 列出当前用户可见的项目
     */
    @GetMapping
    public ResponseEntity<List<ProjectDto>> listProjects() {
        var currentUser = authUtil.getCurrentUser();
        UUID userId = currentUser.getId();
        Map<UUID, Project> visibleProjects = new LinkedHashMap<>();

        projectRepository.findByOwnerUserIdAndArchivedFalseOrderByCreatedAtDesc(userId)
                .forEach(project -> visibleProjects.putIfAbsent(project.getId(), project));

        if (currentUser.getTeamId() != null) {
            projectRepository.findByTeamIdAndArchivedFalseOrderByCreatedAtDesc(currentUser.getTeamId())
                    .forEach(project -> visibleProjects.putIfAbsent(project.getId(), project));
        }

        List<ProjectDto> dtos = visibleProjects.values().stream()
                .filter(project -> !project.isArchived())
                .map(this::toDto)
                .collect(Collectors.toList());

        return ResponseEntity.ok(dtos);
    }

    /**
     * 创建项目
     */
    @PostMapping
    public ResponseEntity<ProjectDto> createProject(@RequestBody CreateProjectRequest request) {
        if (request == null || isBlank(request.getName()) || isBlank(request.getSlug())) {
            return ResponseEntity.badRequest().build();
        }

        UUID userId = authUtil.getCurrentUserId();
        String slug = request.getSlug().trim();

        if (projectRepository.existsBySlug(slug)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        Project project = new Project();
        project.setName(request.getName().trim());
        project.setSlug(slug);
        project.setDescription(request.getDescription());
        project.setOwnerUserId(userId);
        project.setTeamId(request.getTeamId());
        project.setTechStacks(request.getTechStacks() != null ? request.getTechStacks() : new String[0]);

        project = projectRepository.save(project);

        return ResponseEntity.status(HttpStatus.CREATED).body(toDto(project));
    }

    /**
     * 获取项目详情
     */
    @GetMapping("/{id}")
    public ResponseEntity<ProjectDto> getProject(@PathVariable UUID id) {
        Optional<Project> projectOpt = projectRepository.findById(id);

        if (projectOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        Project project = projectOpt.get();

        // 权限检查：用户必须是项目拥有者或团队成员
        if (!canAccessProject(project)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        return ResponseEntity.ok(toDto(project));
    }

    /**
     * 更新项目
     */
    @PutMapping("/{id}")
    @Transactional
    public ResponseEntity<ProjectDto> updateProject(@PathVariable UUID id, @RequestBody UpdateProjectRequest request) {
        Optional<Project> projectOpt = projectRepository.findByIdForUpdate(id);

        if (projectOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        Project project = projectOpt.get();

        // 权限检查：仅项目拥有者可修改
        if (!project.getOwnerUserId().equals(authUtil.getCurrentUserId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        if (project.isArchived()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        if (request == null) {
            return ResponseEntity.badRequest().build();
        }

        if (request.getName() != null) {
            if (isBlank(request.getName())) {
                return ResponseEntity.badRequest().build();
            }
            project.setName(request.getName().trim());
        }
        if (request.getDescription() != null) {
            project.setDescription(request.getDescription());
        }
        if (request.getTechStacks() != null) {
            project.setTechStacks(request.getTechStacks());
        }

        project = projectRepository.save(project);

        return ResponseEntity.ok(toDto(project));
    }

    /**
     * 归档项目
     */
    @DeleteMapping("/{id}")
    @Transactional
    public ResponseEntity<Void> archiveProject(@PathVariable UUID id) {
        Optional<Project> projectOpt = projectRepository.findByIdForUpdate(id);

        if (projectOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        Project project = projectOpt.get();

        if (!project.getOwnerUserId().equals(authUtil.getCurrentUserId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        if (project.isArchived()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        project.setArchived(true);
        projectRepository.save(project);

        return ResponseEntity.noContent().build();
    }

    /**
     * 获取项目绑定的规则列表
     */
    @GetMapping("/{id}/rules")
    public ResponseEntity<List<ProjectRuleDto>> getProjectRules(@PathVariable UUID id) {
        if (!projectRepository.existsById(id)) {
            return ResponseEntity.notFound().build();
        }

        Optional<Project> projectOpt = projectRepository.findById(id);
        if (projectOpt.isPresent() && !canAccessProject(projectOpt.get())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        List<ProjectRule> rules = projectRuleRepository.findByProjectIdOrderByCreatedAt(id);

        List<ProjectRuleDto> dtos = rules.stream()
                .map(this::toRuleDto)
                .collect(Collectors.toList());

        return ResponseEntity.ok(dtos);
    }

    /**
     * 为项目添加规则
     */
    @PostMapping("/{id}/rules")
    @Transactional
    public ResponseEntity<ProjectRuleDto> addProjectRule(@PathVariable UUID id, @RequestBody AddProjectRuleRequest request) {
        Optional<Project> projectOpt = projectRepository.findByIdForUpdate(id);

        if (projectOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        Project project = projectOpt.get();

        if (!project.getOwnerUserId().equals(authUtil.getCurrentUserId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        if (project.isArchived()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        if (request == null || request.getAssetVersionId() == null) {
            return ResponseEntity.badRequest().build();
        }

        Optional<AssetVersion> versionOpt = assetVersionRepository.findById(request.getAssetVersionId());
        if (versionOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        AssetVersion version = versionOpt.get();
        if (!version.isProjectConsumable()) {
            return ResponseEntity.badRequest().build();
        }

        boolean assetAlreadyBound = projectRuleRepository.findByProjectIdOrderByCreatedAt(id).stream()
                .anyMatch(existing -> Objects.equals(existing.getAssetId(), version.getAssetId()));
        if (assetAlreadyBound) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        Asset asset = assets.findById(version.getAssetId()).orElseThrow();
        if (asset.getType() != Asset.Type.RULE || asset.isArchived()) {
            return ResponseEntity.badRequest().build();
        }

        ProjectRule rule = new ProjectRule();
        rule.setProjectId(id);
        rule.setAssetVersionId(request.getAssetVersionId());
        rule.setAssetId(version.getAssetId());
        rule.setEnabled(true);
        rule.setAddedBy(authUtil.getCurrentUserId());

        rule = projectRuleRepository.save(rule);
        audit.append(rule.getAddedBy(), "PROJECT_RULE_BIND", "PROJECT", id,
                Map.of("assetId", rule.getAssetId(), "assetVersionId", rule.getAssetVersionId()));

        return ResponseEntity.status(HttpStatus.CREATED).body(toRuleDto(rule));
    }

    /**
     * 移除项目规则
     */
    @DeleteMapping("/{id}/rules/{assetVersionId}")
    @Transactional
    public ResponseEntity<Void> removeProjectRule(@PathVariable UUID id, @PathVariable UUID assetVersionId) {
        Optional<Project> projectOpt = projectRepository.findByIdForUpdate(id);

        if (projectOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        Project project = projectOpt.get();

        if (!project.getOwnerUserId().equals(authUtil.getCurrentUserId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        if (project.isArchived()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        projectRuleRepository.deleteByProjectIdAndAssetVersionId(id, assetVersionId);

        return ResponseEntity.noContent().build();
    }

    /**
     * 获取项目的合并规则
     */
    @GetMapping("/{id}/merged-rules")
    public ResponseEntity<MergedRulesDto> getMergedRules(@PathVariable UUID id) {
        return ResponseEntity.ok(ruleMergeService.mergeRulesForProject(readableProject(id)).dto());
    }

    /**
     * 下载项目合并规则为 Markdown 格式
     */
    @GetMapping("/{id}/merged-rules/markdown")
    public ResponseEntity<String> getMergedRulesMarkdown(@PathVariable UUID id) {
        RuleMergeService.MergedRulesResult result = ruleMergeService.mergeRulesForProject(readableProject(id));
        String markdown = ruleMergeService.exportToMarkdown(result);

        return ResponseEntity.ok()
                .header("Content-Type", "text/markdown; charset=utf-8")
                .header("Content-Disposition", "attachment; filename=\"rules-" + id + ".md\"")
                .body(markdown);
    }

    @GetMapping("/{id}/assets")
    public List<ProjectAssetDto> getProjectAssets(@PathVariable UUID id) {
        readableProject(id);
        return bundles.list(id);
    }

    public record AssetVersionRequest(UUID assetVersionId) {}

    @PostMapping("/{id}/assets")
    @Transactional
    public ResponseEntity<ProjectAssetDto> bindAsset(@PathVariable UUID id, @RequestBody AssetVersionRequest request) {
        writableProject(id);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(bundles.bind(id, request.assetVersionId(), authUtil.getCurrentUserId()));
    }

    @PutMapping("/{id}/assets/{assetId}/upgrade")
    @Transactional
    public ProjectAssetDto upgradeAsset(@PathVariable UUID id, @PathVariable UUID assetId,
                                         @RequestBody(required = false) AssetVersionRequest request) {
        writableProject(id);
        return bundles.upgradeAsset(id, assetId, request == null ? null : request.assetVersionId(),
                authUtil.getCurrentUserId());
    }

    @PutMapping("/{id}/rules/{assetId}/upgrade")
    @Transactional
    public ProjectRuleDto upgradeRule(@PathVariable UUID id, @PathVariable UUID assetId,
                                       @RequestBody(required = false) AssetVersionRequest request) {
        writableProject(id);
        return toRuleDto(bundles.upgradeRule(id, assetId, request == null ? null : request.assetVersionId(),
                authUtil.getCurrentUserId()));
    }

    @DeleteMapping("/{id}/assets/{assetVersionId}")
    @Transactional
    public ResponseEntity<Void> unbindAsset(@PathVariable UUID id, @PathVariable UUID assetVersionId) {
        writableProject(id);
        bundles.unbind(id, assetVersionId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/manifest")
    public ProjectManifestDto manifest(@PathVariable UUID id) {
        return bundles.snapshot(readableProject(id)).manifest();
    }

    @GetMapping("/{id}/bundle")
    public ResponseEntity<StreamingResponseBody> bundle(@PathVariable UUID id,
                                                        @RequestParam(required = false) String target,
                                                        CurrentUser current, HttpServletRequest request) {
        ProjectBundleService.Snapshot snapshot = bundles.snapshot(readableProject(id));
        String server = ServletUriComponentsBuilder.fromContextPath(request).toUriString();
        return exports.project(snapshot, target, server, current, HttpMethod.GET.matches(request.getMethod()));
    }

    private Project readableProject(UUID id) {
        Project project = projectRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在"));
        if (!canAccessProject(project)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问此项目");
        return project;
    }

    private void writableProject(UUID id) {
        Project project = projectRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在"));
        if (!project.getOwnerUserId().equals(authUtil.getCurrentUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅项目拥有者可修改");
        }
        if (project.isArchived()) throw new ResponseStatusException(HttpStatus.CONFLICT, "项目已归档");
    }

    // 权限检查
    private boolean canAccessProject(Project project) {
        var currentUser = authUtil.getCurrentUser();
        UUID userId = currentUser.getId();

        if (project.getOwnerUserId().equals(userId)) {
            return true;
        }

        return project.getTeamId() != null
                && project.getTeamId().equals(currentUser.getTeamId());
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    // DTO 转换
    private ProjectDto toDto(Project project) {
        ProjectDto dto = new ProjectDto();
        dto.setId(project.getId());
        dto.setName(project.getName());
        dto.setSlug(project.getSlug());
        dto.setDescription(project.getDescription());
        dto.setOwnerUserId(project.getOwnerUserId());
        dto.setTeamId(project.getTeamId());
        dto.setTechStacks(project.getTechStacks());
        dto.setArchived(project.isArchived());
        dto.setCreatedAt(project.getCreatedAt());
        dto.setUpdatedAt(project.getUpdatedAt());
        return dto;
    }

    private ProjectRuleDto toRuleDto(ProjectRule rule) {
        ProjectRuleDto dto = new ProjectRuleDto();
        dto.setId(rule.getId());
        dto.setProjectId(rule.getProjectId());
        dto.setAssetId(rule.getAssetId());
        dto.setAssetVersionId(rule.getAssetVersionId());
        dto.setEnabled(rule.getEnabled());
        dto.setAddedBy(rule.getAddedBy());
        dto.setCreatedAt(rule.getCreatedAt());
        dto.setUpdatedAt(rule.getUpdatedAt());
        return dto;
    }
}
