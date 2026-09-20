package com.company.aiasset.storage;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 本地目录或已挂载的 NAS 文件系统存储。
 *
 * 存放键由服务端生成（uuid 两级分桶），不含任何用户输入的路径成分——
 * 用户提供的文件名只作为展示值存在 asset_files.relative_path，永不参与路径拼接。
 * 这样即使前端传来 `../../etc/passwd` 也影响不到落盘位置。
 *
 * 新附件键带不可变的位置 ID，历史键仍由固定的旧根目录解析。
 * 下载、导出和版本继承共用此处逻辑，无需向用户暴露服务器路径。
 */
@Component
public class FileStorage {

    private static final String UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final Pattern RELATIVE_KEY = Pattern.compile("[0-9a-f]{2}/[0-9a-f]{2}/" + UUID_PATTERN);
    private static final Pattern LOCATION_KEY = Pattern.compile("locations/(" + UUID_PATTERN + ")/(.+)");
    private final StorageSettingsService settings;

    public FileStorage(StorageSettingsService settings) {
        this.settings = settings;
    }

    public record Stored(String storageKey, long sizeBytes, String sha256) {}

    /**
     * 落盘并同时算出 sha256，避免为了取哈希把文件读两遍。
     * 先完整写入同目录临时文件再重命名；优先原子移动，兼容 NAS 不支持该选项的情况。
     */
    public Stored store(InputStream in) throws IOException {
        StorageLocation location = settings.activeLocation();
        String relativeKey = newKey();
        String key = location.id() == null ? relativeKey : "locations/" + location.id() + "/" + relativeKey;
        Path tmp = null;
        long size;
        String hash;
        try {
            Path root = StoragePaths.requireRoot(location, true);
            Path parent = root;
            // 逐层创建并验证，避免 NAS 中的符号链接或 junction 将写入引向根目录之外。
            for (String bucket : relativeKey.substring(0, 5).split("/")) {
                Path next = parent.resolve(bucket);
                try {
                    Files.createDirectory(next);
                } catch (FileAlreadyExistsException ignored) {
                    // 已存在的目录仍须检查其真实位置。
                }
                parent = StoragePaths.within(root, next.toRealPath());
                if (!Files.isDirectory(parent)) throw new IOException("Storage bucket is not a directory");
            }
            Path target = parent.resolve(relativeKey.substring(6));
            tmp = Files.createTempFile(parent, "upload-", ".part");
            MessageDigest digest = sha256();
            try (OutputStream fileOut = Files.newOutputStream(tmp);
                 DigestOutputStream out = new DigestOutputStream(fileOut, digest)) {
                size = in.transferTo(out);
            }
            hash = HexFormat.of().formatHex(digest.digest());
            StoragePaths.requireRoot(location, false);
            StoragePaths.move(tmp, target);
        } catch (IOException | RuntimeException e) {
            if (tmp != null) {
                try { Files.deleteIfExists(tmp); }
                catch (IOException cleanup) { e.addSuppressed(cleanup); }
            }
            if (e instanceof IOException io) throw StoragePaths.unavailable(io);
            throw e;
        }
        return new Stored(key, size, hash);
    }

    public InputStream open(String storageKey) throws IOException {
        try {
            return Files.newInputStream(resolve(storageKey));
        } catch (NoSuchFileException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "附件内容缺失", e);
        } catch (IOException e) {
            throw StoragePaths.unavailable(e);
        }
    }

    public boolean exists(String storageKey) {
        try {
            return Files.readAttributes(resolve(storageKey), BasicFileAttributes.class).isRegularFile();
        } catch (NoSuchFileException e) {
            return false;
        } catch (IOException e) {
            throw StoragePaths.unavailable(e);
        }
    }

    public void delete(String storageKey) throws IOException {
        try {
            Files.deleteIfExists(resolve(storageKey));
        } catch (NoSuchFileException ignored) {
            // 已删除的附件无需再次删除。
        } catch (IOException e) {
            throw StoragePaths.unavailable(e);
        }
    }

    private String newKey() {
        String id = UUID.randomUUID().toString();
        // 两级分桶：单目录文件数过万后某些文件系统的目录遍历会变慢。
        return id.substring(0, 2) + "/" + id.substring(2, 4) + "/" + id;
    }

    /**
     * 严格解析服务端键，既检查相对路径，也检查真实路径，避免路径穿越和链接逃逸。
     */
    private Path resolve(String storageKey) throws IOException {
        if (storageKey == null) throw new IllegalArgumentException("非法存储键");
        String relativeKey = storageKey;
        StorageLocation location;
        var match = LOCATION_KEY.matcher(storageKey);
        if (match.matches()) {
            relativeKey = match.group(2);
            if (!RELATIVE_KEY.matcher(relativeKey).matches()) throw new IllegalArgumentException("非法存储键");
            location = settings.findLocation(UUID.fromString(match.group(1)));
        } else {
            if (!RELATIVE_KEY.matcher(relativeKey).matches()) throw new IllegalArgumentException("非法存储键");
            location = settings.legacyLocation();
        }
        Path root;
        try {
            root = StoragePaths.requireRoot(location, false);
        } catch (IOException e) {
            // 根目录失联不是“附件不存在”，不可让打包下载悄悄跳过 NAS 文件。
            throw StoragePaths.unavailable(e);
        }
        return StoragePaths.within(root, root.resolve(relativeKey).toRealPath());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
