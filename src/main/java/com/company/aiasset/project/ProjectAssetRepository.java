package com.company.aiasset.project;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectAssetRepository extends JpaRepository<ProjectAsset, UUID> {
    boolean existsByAssetId(UUID assetId);

    boolean existsByProjectIdAndAssetId(UUID projectId, UUID assetId);

    @EntityGraph(attributePaths = {"asset", "version"})
    Optional<ProjectAsset> findByProjectIdAndAssetId(UUID projectId, UUID assetId);

    @Query("""
            select pa from ProjectAsset pa join fetch pa.asset a join fetch pa.version
            where pa.projectId = :projectId order by a.slug
            """)
    List<ProjectAsset> findForProject(@Param("projectId") UUID projectId);

    void deleteByProjectIdAndVersionId(UUID projectId, UUID versionId);
}
