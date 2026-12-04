package com.company.aiasset.asset;

import com.company.aiasset.storage.FileStorage;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class ZipExportArchive {
    private record Entry(byte[] content, String storageKey) {}

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Set<String> filePaths = new HashSet<>();
    private final Set<String> directories = new HashSet<>();
    private final boolean workspace;

    ZipExportArchive(boolean workspace) {
        this.workspace = workspace;
    }

    void text(String path, String content) {
        add(path, new Entry(content.getBytes(StandardCharsets.UTF_8), null));
    }

    void attachment(String directory, AssetFile file) {
        String path = directory + file.getRelativePath();
        if (file.getStorageKey() != null) {
            add(path, new Entry(null, file.getStorageKey()));
        } else if (workspace && file.getTextContent() != null) {
            text(path, file.getTextContent());
        } else {
            throw missing();
        }
    }

    private void add(String path, Entry entry) {
        if (workspace) {
            if (path.indexOf('\\') >= 0 || path.indexOf(':') >= 0 || path.indexOf('\0') >= 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "导出路径无效：" + path);
            }
            for (String part : path.split("/", -1)) {
                if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "导出路径无效：" + path);
                }
            }
            // 同一 ZIP 在大小写不敏感的工作区中也应能完整解压。
            String normalized = path.toLowerCase(Locale.ROOT);
            if (!filePaths.add(normalized) || directories.contains(normalized)) throw conflict(path);
            for (int slash = normalized.indexOf('/'); slash >= 0; slash = normalized.indexOf('/', slash + 1)) {
                String folder = normalized.substring(0, slash);
                if (filePaths.contains(folder)) throw conflict(path);
                directories.add(folder);
            }
        }
        if (entries.putIfAbsent(path, entry) != null) throw conflict(path);
    }

    void preflight(FileStorage storage) {
        for (Entry entry : entries.values()) {
            if (entry.storageKey() != null && !storage.exists(entry.storageKey())) throw missing();
        }
    }

    void stream(OutputStream out, FileStorage storage) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (var file : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                Entry entry = file.getValue();
                if (entry.content() != null) {
                    zip.write(entry.content());
                } else {
                    try (InputStream in = storage.open(entry.storageKey())) {
                        in.transferTo(zip);
                    }
                }
                zip.closeEntry();
            }
        }
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "附件内容缺失，无法完整导出");
    }

    private static ResponseStatusException conflict(String path) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "导出路径冲突：" + path);
    }
}
