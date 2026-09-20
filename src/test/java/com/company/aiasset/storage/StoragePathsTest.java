package com.company.aiasset.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StoragePathsTest {
    @TempDir Path temp;

    @Test
    void probeChecksRealOperationsAndLeavesAnExistingDirectoryClean() throws Exception {
        Path root = Files.createDirectory(temp.resolve("NAS 附件 folder"));
        assertEquals(root.toRealPath(), StoragePaths.probe(" " + root + " "));
        try (var entries = Files.list(root)) { assertEquals(0, entries.count()); }
    }

    @Test
    void rejectsMissingDirectoriesWithoutCreatingThemAndRejectsFiles() throws Exception {
        Path missing = temp.resolve("missing/nas");
        assertBadPath(missing.toString());
        assertFalse(Files.exists(temp.resolve("missing")));
        Path file = Files.writeString(temp.resolve("file"), "untouched");
        assertBadPath(file.toString());
        assertEquals("untouched", Files.readString(file));
    }

    @Test
    void rejectsRelativePathsUrlsAndInvalidInput() {
        for (String value : new String[]{null, "", "   ", "./data/files", "../files", "smb://nas/share",
                "nfs://nas/share", "https://nas/share", "\\\\?\\C:\\data", "\\\\.\\C:\\data",
                temp + "\u0000bad", "x".repeat(2049)}) {
            assertBadPath(value);
        }
        assertBadPath(StoragePaths.serverPlatform().equals("WINDOWS") ? "/mnt/nas/files" : "C:\\nas\\files");
    }

    @Test
    void handlesNasProvidersWithoutAtomicMoveSupport() throws Exception {
        Path source = Files.writeString(temp.resolve("upload.part"), "complete bytes");
        Path target = temp.resolve("stored-file");
        try (MockedStatic<Files> mocked = mockStatic(Files.class)) {
            mocked.when(() -> Files.move(source, target, StandardCopyOption.ATOMIC_MOVE))
                    .thenThrow(new AtomicMoveNotSupportedException(source.toString(), target.toString(), "NAS provider"));
            mocked.when(() -> Files.move(source, target)).thenAnswer(invocation -> {
                source.getFileSystem().provider().move(source, target);
                return target;
            });
            StoragePaths.move(source, target);
        }
        assertFalse(Files.exists(source));
        assertEquals("complete bytes", Files.readString(target));
    }

    private void assertBadPath(String input) {
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> StoragePaths.probe(input));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }
}
