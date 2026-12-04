package com.company.aiasset.statistics;

import com.company.aiasset.asset.AssetDownloadRepository;
import com.company.aiasset.asset.AssetRepository;
import com.company.aiasset.asset.AssetVersionRepository;
import com.company.aiasset.user.UserRepository;
import com.company.aiasset.security.CurrentUser;
import com.company.aiasset.user.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
public class StatisticsService {

    private final AssetRepository assets;
    private final AssetVersionRepository versions;
    private final AssetDownloadRepository downloads;
    private final UserRepository users;
    private final JdbcTemplate jdbc;

    public StatisticsService(AssetRepository assets,
                            AssetVersionRepository versions,
                            AssetDownloadRepository downloads,
                            UserRepository users, JdbcTemplate jdbc) {
        this.assets = assets;
        this.versions = versions;
        this.downloads = downloads;
        this.users = users;
        this.jdbc = jdbc;
    }

    public StatisticsController.OverviewStats getOverview() {
        long totalAssets = assets.count();
        long publishedAssets = assets.countPublished();
        long draftAssets = versions.countByStatus("DRAFT");
        long totalDownloads = downloads.count();
        long totalUsers = users.count();

        return new StatisticsController.OverviewStats(
                totalAssets,
                publishedAssets,
                draftAssets,
                totalDownloads,
                totalUsers
        );
    }

    public List<StatisticsController.PopularAssetStats> getPopularAssets(int limit, Instant since) {
        return downloads.findPopularAssets(since, limit);
    }

    public List<StatisticsController.ActiveUserStats> getActiveUsers(int limit, Instant since) {
        return assets.findActiveUsers(since, limit);
    }

    public List<StatisticsController.DownloadRecord> getRecentDownloads(int limit) {
        return downloads.findRecentDownloads(limit);
    }

    public StatisticsController.Governance governance(CurrentUser current) {
        var channels = jdbc.query("""
                SELECT c.channel, count(d.id)
                FROM (VALUES ('WEB'), ('CLI'), ('MCP')) c(channel)
                LEFT JOIN asset_downloads d ON c.channel=d.channel
                GROUP BY c.channel
                """, (rs, row) -> new StatisticsController.ChannelCount(rs.getString(1), rs.getLong(2)));
        var projects = jdbc.queryForObject("""
                WITH bindings AS (
                    SELECT project_id, asset_id, asset_version_id FROM project_rules WHERE enabled
                    UNION ALL
                    SELECT project_id, asset_id, asset_version_id FROM project_assets WHERE enabled
                )
                SELECT count(DISTINCT p.id),
                       count(DISTINCT p.id) FILTER (WHERE a.type IN ('RULE','SKILL') AND EXISTS (
                           SELECT 1 FROM asset_versions latest WHERE latest.asset_id=a.id
                           AND latest.status='PUBLISHED' AND latest.version_no > pinned.version_no
                       ))
                FROM bindings b JOIN projects p ON p.id=b.project_id AND NOT p.archived
                JOIN assets a ON a.id=b.asset_id AND NOT a.archived
                JOIN asset_versions pinned ON pinned.id=b.asset_version_id
                WHERE pinned.status IN ('PUBLISHED','DEPRECATED')
                """, (rs, row) -> new StatisticsController.ProjectHealth(rs.getLong(1), rs.getLong(2)));
        var pending = jdbc.query("""
                SELECT f.id, a.id, a.name, f.content, f.created_at, count(*) OVER ()
                FROM asset_feedbacks f JOIN assets a ON a.id=f.asset_id AND NOT a.archived
                WHERE f.kind='OUTDATED_REPORT' AND f.status='OPEN' AND (? OR a.owner_user_id=?)
                ORDER BY f.created_at DESC, f.id DESC LIMIT 20
                """, (rs, row) -> new StatisticsController.PendingReport(
                rs.getObject(1, java.util.UUID.class), rs.getObject(2, java.util.UUID.class),
                rs.getString(3), rs.getString(4), rs.getTimestamp(5).toInstant(), rs.getLong(6)),
                current.hasRole(User.Role.ADMIN), current.user().getId());
        return new StatisticsController.Governance(channels, projects, pending.isEmpty() ? 0 : pending.getFirst().total(), pending);
    }
}
