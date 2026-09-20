package com.company.aiasset.storage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

class FileStorageTest {
    @TempDir Path temp;
    StorageSettingsService settings;
    FileStorage storage;
    StorageLocation legacy;

    @BeforeEach
    void setup() {
        settings = mock(StorageSettingsService.class);
        legacy = new StorageLocation(null, temp.resolve("default"));
        when(settings.activeLocation()).thenReturn(legacy);
        when(settings.legacyLocation()).thenReturn(legacy);
        storage = new FileStorage(settings);
    }

    @Test
    void defaultStorageKeepsLegacyKeysAndReturnsCorrectBytesSizeAndHash() throws Exception {
        byte[] content = "旧附件内容".getBytes(StandardCharsets.UTF_8);
        FileStorage.Stored stored = storage.store(new ByteArrayInputStream(content));
        assertTrue(stored.storageKey().matches("[a-f0-9]{2}/[a-f0-9]{2}/[a-f0-9-]{36}"));
        assertEquals(content.length, stored.sizeBytes());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)), stored.sha256());
        assertArrayEquals(content, Files.readAllBytes(legacy.root().resolve(stored.storageKey())));
        assertContent(storage, stored.storageKey(), content);
    }

    @Test
    void configuredUploadsUseTheirRegisteredLocationAndLegacyFilesStayReadable() throws Exception {
        FileStorage.Stored old = storage.store(bytes("old"));
        StorageLocation nas = nas("共享目录");
        when(settings.activeLocation()).thenReturn(nas);
        FileStorage.Stored stored = storage.store(bytes("new"));
        assertTrue(stored.storageKey().startsWith("locations/" + nas.id() + "/"));
        String relativeKey = stored.storageKey().substring(("locations/" + nas.id() + "/").length());
        assertEquals("new", Files.readString(nas.root().resolve(relativeKey)));
        assertFalse(Files.exists(legacy.root().resolve(relativeKey)));
        assertContent(storage, old.storageKey(), "old".getBytes(StandardCharsets.UTF_8));
        assertContent(storage, stored.storageKey(), "new".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void changingConfigurationDuringAnUploadDoesNotSplitItsLocation() throws Exception {
        StorageLocation first = nas("first"), second = nas("second");
        AtomicReference<StorageLocation> active = new AtomicReference<>(first);
        when(settings.activeLocation()).thenAnswer(invocation -> active.get());
        InputStream switching = new ByteArrayInputStream("in flight".getBytes(StandardCharsets.UTF_8)) {
            @Override public long transferTo(OutputStream out) throws IOException {
                active.set(second);
                return super.transferTo(out);
            }
        };
        FileStorage.Stored before = storage.store(switching);
        FileStorage.Stored after = storage.store(bytes("next upload"));
        assertTrue(before.storageKey().contains(first.id().toString()));
        assertTrue(after.storageKey().contains(second.id().toString()));
        assertContent(storage, before.storageKey(), "in flight".getBytes(StandardCharsets.UTF_8));
        assertContent(storage, after.storageKey(), "next upload".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void missingMountMarkerRejectsUploadsAndDownloadsWithoutFallingBack() throws Exception {
        StorageLocation nas = nas("mount");
        when(settings.activeLocation()).thenReturn(nas);
        FileStorage.Stored stored = storage.store(bytes("on NAS"));
        Files.move(nas.root(), temp.resolve("disconnected-share"));
        Files.createDirectory(nas.root()); // 模拟卸载后仍存在的本地挂载点。

        assertUnavailable(() -> storage.store(bytes("must not reach local disk")));
        assertUnavailable(() -> storage.exists(stored.storageKey()));
        assertUnavailable(() -> storage.open(stored.storageKey()));
        try (var entries = Files.list(nas.root())) { assertEquals(0, entries.count()); }
        assertFalse(Files.exists(legacy.root()));
    }

    @Test
    void missingConfiguredRootIsNeverRecreated() throws Exception {
        StorageLocation nas = nas("mount");
        when(settings.activeLocation()).thenReturn(nas);
        Files.move(nas.root(), temp.resolve("away"));
        assertUnavailable(() -> storage.store(bytes("data")));
        assertFalse(Files.exists(nas.root()));
    }

    @Test
    void failedUploadCleansTemporaryFile() throws Exception {
        InputStream broken = new InputStream() {
            private boolean first = true;
            @Override public int read() throws IOException {
                if (first) { first = false; return 'a'; }
                throw new IOException("Disconnected input");
            }
        };
        assertUnavailable(() -> storage.store(broken));
        try (var entries = Files.walk(legacy.root())) {
            assertEquals(0, entries.filter(Files::isRegularFile).count());
        }
    }

    @Test
    void distinguishesMissingFileFromUnavailableStorage() throws Exception {
        StorageLocation nas = nas("nas");
        String key = "locations/" + nas.id() + "/aa/bb/" + UUID.randomUUID();
        assertFalse(storage.exists(key));
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> storage.open(key));
        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
        storage.delete(key);
    }

    @Test
    void rejectsMalformedAndEscapingStorageKeysBeforeAnyFileAccess() {
        for (String key : new String[]{"../secret", "/etc/passwd", "C:\\secret", "aa/bb/../../../secret",
                "locations/" + UUID.randomUUID() + "/../secret", "locations/not-a-uuid/aa/bb/file", "", null}) {
            assertThrows(IllegalArgumentException.class, () -> storage.exists(key));
        }
        verifyNoInteractions(settings);
    }

    @Test
    void rejectsFileSymlinksThatEscapeTheRoot() throws Exception {
        Files.createDirectories(legacy.root().resolve("aa/bb"));
        Path outside = Files.writeString(temp.resolve("private.txt"), "private");
        String key = "aa/bb/" + UUID.randomUUID();
        try {
            Files.createSymbolicLink(legacy.root().resolve(key), outside);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "Host does not permit symbolic links: " + e.getClass().getSimpleName());
        }
        assertUnavailable(() -> storage.exists(key));
        assertUnavailable(() -> storage.open(key));
        assertEquals("private", Files.readString(outside));
    }

    @Test
    void corruptedMarkerRejectsTheDirectory() throws Exception {
        StorageLocation nas = nas("nas");
        when(settings.activeLocation()).thenReturn(nas);
        Files.writeString(StoragePaths.marker(nas), UUID.randomUUID().toString());
        assertUnavailable(() -> storage.store(bytes("data")));
    }

    private StorageLocation nas(String folder) throws IOException {
        StorageLocation location = new StorageLocation(UUID.randomUUID(), Files.createDirectory(temp.resolve(folder)));
        StoragePaths.createMarker(location);
        when(settings.findLocation(location.id())).thenReturn(location);
        return location;
    }

    private ByteArrayInputStream bytes(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    private void assertContent(FileStorage target, String key, byte[] expected) throws Exception {
        assertTrue(target.exists(key));
        try (InputStream in = target.open(key)) { assertArrayEquals(expected, in.readAllBytes()); }
    }

    private void assertUnavailable(org.junit.jupiter.api.function.Executable operation) {
        ResponseStatusException error = assertThrows(ResponseStatusException.class, operation);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatusCode());
    }
}
