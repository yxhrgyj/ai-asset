package com.company.aiasset.project;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProjectRuleRepository extends JpaRepository<ProjectRule, UUID> {

    /**
     * 查找项目的所有规则绑定
     */
    List<ProjectRule> findByProjectIdOrderByCreatedAt(UUID projectId);

    /**
     * 检查项目是否已绑定某个资产版本
     */
    boolean existsByProjectIdAndAssetVersionId(UUID projectId, UUID assetVersionId);

    /**
     * 删除项目的某个规则绑定
     */
    void deleteByProjectIdAndAssetVersionId(UUID projectId, UUID assetVersionId);

    Optional<ProjectRule> findByProjectIdAndAssetId(UUID projectId, UUID assetId);
}
