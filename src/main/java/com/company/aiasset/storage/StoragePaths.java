package com.company.aiasset.storage;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;
import java.util.UUID;

final class StoragePaths {
    private StoragePaths() {}

    static String serverPlatform() {
        return File.separatorChar == '\\' ? "WINDOWS" : "POSIX";
    }

    static Path parse(String input) {
        if (input == null || input.isBlank()) {
            throw invalid("请输入 NAS 路径");
        }
        String value = input.trim();
        if (value.length() > 2048 || value.chars().anyMatch(Character::isISOControl)
                || value.contains("://") || value.startsWith("\\\\?\\") || value.startsWith("\\\\.\\")) {
            throw invalid("请输入有效的服务器目录路径，不支持网址、设备路径或控制字符");
        }
        try {
            Path path = Path.of(value);
            if (!path.isAbsolute()) {
                throw invalid(serverPlatform().equals("WINDOWS")
                        ? "后端运行于 Windows，请填写 UNC 共享路径（\\\\NAS\\共享目录\\附件）或绝对盘符路径"
                        : "请填写后端服务器上的绝对挂载路径，例如 /mnt/nas/ai-assets");
            }
            return path.normalize();
        } catch (InvalidPathException e) {
            throw invalid("NAS 路径格式不正确");
        }
    }

    /** 不自动创建根目录，防止拼错路径或挂载失败时写入本地目录。 */
    static Path probe(String input) {
        Path path = parse(input);
        Path probeDir = null;
        IOException failure = null;
        try {
            path = path.toRealPath();
            if (!Files.isDirectory(path)) {
                throw new NotDirectoryException(path.toString());
            }
            probeDir = Files.createTempDirectory(path, ".ai-asset-probe-");
            Path source = probeDir.resolve("write-test");
            Path target = probeDir.resolve("read-test");
            byte[] expected = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
            Files.write(source, expected, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            move(source, target);
            if (!Arrays.equals(expected, Files.readAllBytes(target))) {
                throw new IOException("Storage read-back mismatch");
            }
        } catch (IOException e) {
            failure = e;
        } finally {
            if (probeDir != null) {
                for (Path item : new Path[]{probeDir.resolve("write-test"), probeDir.resolve("read-test"), probeDir}) {
                    try {
                        Files.deleteIfExists(item);
                    } catch (IOException e) {
                        if (failure == null) failure = e;
                        else failure.addSuppressed(e);
                    }
                }
            }
        }
        if (failure instanceof NoSuchFileException) {
            throw invalid("目录不存在或 NAS 尚未挂载，请先创建目录并确认后端服务器能够访问");
        }
        if (failure instanceof NotDirectoryException) {
            throw invalid("NAS 路径必须是目录，不能是文件");
        }
        if (failure != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "目录读写测试失败，请检查 NAS 连接、剩余空间，以及后端运行账号的创建、读取、移动和删除权限", failure);
        }
        if (path.toString().length() > 2048) throw invalid("解析后的目录路径过长");
        return path;
    }

    static Path marker(StorageLocation location) {
        return location.root().resolve(".ai-asset-storage-" + location.id());
    }

    static void createMarker(StorageLocation location) throws IOException {
        Files.writeString(marker(location), location.id().toString(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        requireRoot(location, false);
    }

    static Path requireRoot(StorageLocation location, boolean createDefault) throws IOException {
        if (location.id() == null && createDefault) {
            Files.createDirectories(location.root());
        }
        Path root = location.root().toRealPath();
        if (!Files.isDirectory(root)) throw new NotDirectoryException(root.toString());
        if (location.id() != null) {
            Path marker = marker(location);
            // 挂载失效但本地挂载点仍存在时，也不能静默落到本地磁盘。
            if (Files.isSymbolicLink(marker) || !Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(marker) != 36
                    || !Files.readString(marker, StandardCharsets.UTF_8).equals(location.id().toString())) {
                throw new IOException("Storage location marker is missing or inconsistent");
            }
        }
        return root;
    }

    static Path within(Path root, Path realPath) throws IOException {
        if (!realPath.startsWith(root)) {
            throw new IOException("Storage path escapes its registered directory");
        }
        return realPath;
    }

    static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            // 部分 SMB/NFS 不支持 ATOMIC_MOVE；完整写入后同目录重命名，成功前不入库。
            Files.move(source, target);
        }
    }

    static ResponseStatusException unavailable(IOException cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "附件存储暂不可用，请联系管理员检查 NAS 挂载、存储标记及读写权限", cause);
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
