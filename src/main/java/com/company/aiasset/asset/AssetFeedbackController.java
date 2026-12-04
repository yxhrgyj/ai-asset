package com.company.aiasset.asset;

import com.company.aiasset.security.CurrentUser;
import com.company.aiasset.security.CurrentUserResolver;
import com.company.aiasset.user.User;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/assets/{id}")
public class AssetFeedbackController {
    private final AssetService assets;
    private final AssetVersionRepository versions;
    private final JdbcTemplate jdbc;

    public AssetFeedbackController(AssetService assets, AssetVersionRepository versions, JdbcTemplate jdbc) {
        this.assets = assets;
        this.versions = versions;
        this.jdbc = jdbc;
    }

    public record Feedback(UUID id, Integer versionNo, String kind, String content, String status,
                           String author, java.time.Instant createdAt) {}
    public record FeedbackView(long upvotes, boolean upvoted, List<Feedback> items) {}
    public record Submission(String kind, String content, Integer versionNo) {}
    public record VoteRequest(Boolean upvoted) {}
    public record Vote(long upvotes, boolean upvoted) {}

    @GetMapping("/feedbacks")
    public FeedbackView list(@PathVariable UUID id, Authentication authentication,
                             @RequestParam(defaultValue = "0") int page) {
        published(id);
        CurrentUser actor = CurrentUserResolver.fromAuthentication(authentication);
        Vote vote = votes(id, actor);
        var entries = jdbc.query("""
                SELECT f.id, v.version_no, f.kind, f.content, f.status, u.display_name, f.created_at
                FROM asset_feedbacks f JOIN users u ON u.id=f.user_id
                LEFT JOIN asset_versions v ON v.id=f.asset_version_id
                WHERE f.asset_id=? AND f.kind<>'UPVOTE'
                ORDER BY f.created_at DESC, f.id DESC LIMIT 50 OFFSET ?
                """, (rs, row) -> new Feedback(rs.getObject(1, UUID.class), rs.getObject(2, Integer.class),
                rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                rs.getTimestamp(7).toInstant()), id, 50L * Math.max(0, page));
        return new FeedbackView(vote.upvotes(), vote.upvoted(), entries);
    }

    @PostMapping("/feedbacks")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, UUID> submit(@PathVariable UUID id, @RequestBody Submission request, CurrentUser current) {
        assets.findForUpdate(id);
        AssetVersion latest = published(id);
        if (request.kind() == null || !Set.of("COMMENT", "OUTDATED_REPORT").contains(request.kind())
                || request.content() == null || request.content().isBlank() || request.content().length() > 4000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写有效的反馈类型和内容，最多 4000 字");
        }
        AssetVersion selected = request.versionNo() == null ? latest : versions.findByAssetIdAndVersionNoAndStatus(
                id, request.versionNo(), AssetVersion.Status.PUBLISHED).orElseThrow(AssetFeedbackController::missing);
        UUID feedbackId = jdbc.queryForObject("""
                INSERT INTO asset_feedbacks(asset_id,asset_version_id,user_id,kind,content)
                VALUES (?,?,?,?,?) RETURNING id
                """, UUID.class, id, selected.getId(), current.user().getId(), request.kind(), request.content().strip());
        return Map.of("id", feedbackId);
    }

    @PostMapping("/upvote")
    @Transactional
    public Vote upvote(@PathVariable UUID id, @RequestBody(required = false) VoteRequest request, CurrentUser current) {
        assets.findForUpdate(id);
        var version = published(id);
        boolean desired = request != null && request.upvoted() != null ? request.upvoted() : !votes(id, current).upvoted();
        UUID user = current.user().getId();
        if (desired) {
            jdbc.update("""
                    INSERT INTO asset_feedbacks(asset_id,asset_version_id,user_id,kind) VALUES (?,?,?,'UPVOTE')
                    ON CONFLICT DO NOTHING
                    """, id, version.getId(), user);
        } else {
            jdbc.update("DELETE FROM asset_feedbacks WHERE asset_id=? AND user_id=? AND kind='UPVOTE'", id, user);
        }
        return votes(id, current);
    }

    @PostMapping("/feedbacks/{feedbackId}/resolve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void resolve(@PathVariable UUID id, @PathVariable UUID feedbackId, CurrentUser current) {
        Asset asset = assets.findForUpdate(id);
        if (!asset.getOwnerUserId().equals(current.user().getId()) && !current.hasRole(User.Role.ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅资产负责人或管理员可以处理");
        }
        int changed = jdbc.update("""
                UPDATE asset_feedbacks SET status='RESOLVED', resolved_by=COALESCE(resolved_by, ?),
                resolved_at=COALESCE(resolved_at, now()) WHERE id=? AND asset_id=? AND kind='OUTDATED_REPORT'
                """, current.user().getId(), feedbackId, id);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有此资产的失效上报");
    }

    private Vote votes(UUID id, CurrentUser actor) {
        return jdbc.queryForObject("""
                SELECT count(*), coalesce(bool_or(user_id = ?), false)
                FROM asset_feedbacks WHERE asset_id=? AND kind='UPVOTE'
                """, (rs, row) -> new Vote(rs.getLong(1), rs.getBoolean(2)), actor == null ? null : actor.user().getId(), id);
    }

    private AssetVersion published(UUID id) {
        if (assets.mustFind(id).isArchived()) throw missing();
        return versions.findLatestPublished(id).orElseThrow(AssetFeedbackController::missing);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "资产或版本不可用");
    }
}
