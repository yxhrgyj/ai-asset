package com.company.aiasset.storage;

import com.company.aiasset.audit.AuditLogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class StorageSettingsService {
    private static final Logger log = LoggerFactory.getLogger(StorageSettingsService.class);
    private final JdbcTemplate jdbc;
    private final Path defaultRoot;
    private final AuditLogService audit;

    public StorageSettingsService(JdbcTemplate jdbc, @Value("${app.storage.root}") String defaultRoot,
                                  AuditLogService audit) {
        this.jdbc = jdbc;
        this.defaultRoot = Path.of(defaultRoot).toAbsolutePath().normalize();
        this.audit = audit;
    }

    public record Settings(String path, boolean configured, String serverPlatform,
                           List<String> historicalPaths, Instant updatedAt) {}
    public record Probe(String path, String message, Instant checkedAt) {}
    private record Snapshot(StorageLocation active, Path legacyRoot, Instant updatedAt) {}

    public Settings get() {
        Optional<Snapshot> saved = snapshot();
        if (saved.isEmpty()) {
            return new Settings(defaultRoot.toString(), false, StoragePaths.serverPlatform(), List.of(), null);
        }
        Snapshot state = saved.get();
        LinkedHashSet<Path> paths = new LinkedHashSet<>();
        paths.add(state.legacyRoot());
        jdbc.queryForList("SELECT root_path FROM attachment_storage_locations ORDER BY created_at, id", String.class)
                .stream().map(Path::of).forEach(paths::add);
        paths.remove(state.active().root());
        return new Settings(state.active().root().toString(), true, StoragePaths.serverPlatform(),
                paths.stream().map(Path::toString).toList(), state.updatedAt());
    }

    public Probe test(String path) {
        Path root = StoragePaths.probe(path);
        return new Probe(root.toString(), "读写测试通过：目录可创建、写入、读取、移动和删除文件", Instant.now());
    }

    @Transactional
    public Settings save(String path, UUID userId) {
        Path root = StoragePaths.probe(path);
        Optional<Snapshot> previous = snapshot();
        if (previous.isPresent() && previous.get().active().root().equals(root)) {
            try {
                StoragePaths.requireRoot(previous.get().active(), false);
            } catch (IOException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "原存储标记不可用，请恢复 NAS 挂载及标记文件后重试", e);
            }
            return get();
        }

        StorageLocation location = new StorageLocation(UUID.randomUUID(), root);
        try {
            StoragePaths.createMarker(location);
        } catch (IOException e) {
            removeUncommittedMarker(location);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无法创建存储标记，请检查 NAS 读写权限", e);
        }
        // 配置提交失败时，仅移除本次新建的标记，绝不触碰附件。
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) removeUncommittedMarker(location);
            }
        });

        jdbc.update("INSERT INTO attachment_storage_locations(id, root_path) VALUES (?, ?)", location.id(), root.toString());
        jdbc.update("""
                INSERT INTO attachment_storage_settings(id, active_location_id, legacy_root_path, updated_by)
                VALUES (1, ?, ?, ?)
                ON CONFLICT (id) DO UPDATE SET active_location_id = EXCLUDED.active_location_id,
                    updated_by = EXCLUDED.updated_by, updated_at = clock_timestamp()
                """, location.id(), defaultRoot.toString(), userId);
        audit.append(userId, "STORAGE_CONFIG_UPDATE", "STORAGE", location.id(),
                Map.of("path", root.toString()));
        return get();
    }

    /** 每次上传只获取一次快照；切换路径不会改变正在上传的附件归属。 */
    public StorageLocation activeLocation() {
        return snapshot().map(Snapshot::active).orElseGet(() -> new StorageLocation(null, defaultRoot));
    }

    public StorageLocation legacyLocation() {
        Path root = snapshot().map(Snapshot::legacyRoot).orElse(defaultRoot);
        return new StorageLocation(null, root);
    }

    public StorageLocation findLocation(UUID id) {
        return jdbc.query("SELECT root_path FROM attachment_storage_locations WHERE id = ?",
                        (rs, row) -> new StorageLocation(id, Path.of(rs.getString("root_path"))), id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE, "附件的存储位置配置缺失，请联系管理员"));
    }

    private Optional<Snapshot> snapshot() {
        return jdbc.query("""
                SELECT s.active_location_id, l.root_path, s.legacy_root_path, s.updated_at
                FROM attachment_storage_settings s
                JOIN attachment_storage_locations l ON l.id = s.active_location_id
                WHERE s.id = 1
                """, (rs, row) -> new Snapshot(
                new StorageLocation(rs.getObject("active_location_id", UUID.class), Path.of(rs.getString("root_path"))),
                Path.of(rs.getString("legacy_root_path")), rs.getTimestamp("updated_at").toInstant()))
                .stream().findFirst();
    }

    private void removeUncommittedMarker(StorageLocation location) {
        try {
            Files.deleteIfExists(StoragePaths.marker(location));
        } catch (IOException e) {
            log.warn("Could not remove uncommitted storage marker {}", location.id());
        }
    }
}
