package com.company.aiasset.storage;

import com.company.aiasset.audit.AuditLogService;

import com.company.aiasset.asset.*;
import com.company.aiasset.security.CurrentUser;
import com.company.aiasset.user.User;
import com.company.aiasset.user.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class StorageSettingsTest {
    private static final Path ROOT = temporaryRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", () -> ROOT.resolve("legacy").toString());
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired StorageSettingsService settings;
    @Autowired AuditLogService audit;
    @Autowired FileStorage storage;
    @Autowired AssetService assets;
    @Autowired AssetVersionRepository versions;
    @Autowired AssetFileRepository files;
    @Autowired AssetExportController exports;
    User admin;

    @BeforeEach
    void isolateConfiguration() {
        // 测试事务回滚；不能让已有运行配置把测试上传写到真实 NAS。
        jdbc.update("DELETE FROM attachment_storage_settings");
        admin = user(User.Role.ADMIN);
    }

    @AfterAll
    static void removeOwnTemporaryFiles() throws IOException {
        try (var paths = Files.walk(ROOT)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    @Test
    void configurationAndProbeAreRestrictedToAdministrators() throws Exception {
        Path directory = directory();
        for (String method : List.of("GET", "PUT", "POST")) {
            mvc.perform(request(method, directory)).andExpect(status().isUnauthorized());
            for (User.Role role : List.of(User.Role.USER, User.Role.AUTHOR, User.Role.APPROVER)) {
                mvc.perform(request(method, directory).sessionAttr("USER_ID", user(role).getId()))
                        .andExpect(status().isForbidden());
            }
        }
        try (var entries = Files.list(directory)) { assertEquals(0, entries.count()); }
        mvc.perform(get("/api/admin/storage").sessionAttr("USER_ID", admin.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.configured").value(false))
                .andExpect(jsonPath("$.path").value(ROOT.resolve("legacy").toString()));
    }

    @Test
    void probeDoesNotChangeSettingsAndSaveWorksWithoutAnEarlierProbe() throws Exception {
        Path directory = directory();
        mvc.perform(request("POST", directory).sessionAttr("USER_ID", admin.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.path").value(directory.toRealPath().toString()))
                .andExpect(jsonPath("$.checkedAt").isNotEmpty());
        assertFalse(settings.get().configured());
        try (var entries = Files.list(directory)) { assertEquals(0, entries.count()); }

        mvc.perform(request("PUT", directory).sessionAttr("USER_ID", admin.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.updatedAt").isNotEmpty());
        assertEquals(directory.toRealPath().toString(), settings.get().path());
        assertTrue(Files.exists(StoragePaths.marker(settings.activeLocation())));
        assertEquals(admin.getId(), jdbc.queryForObject("SELECT updated_by FROM attachment_storage_settings WHERE id = 1", UUID.class));
        assertEquals(directory.toRealPath().toString(), jdbc.queryForObject("""
                SELECT detail->>'path' FROM audit_logs
                WHERE actor_user_id = ? AND action = 'STORAGE_CONFIG_UPDATE'
                """, String.class, admin.getId()));
    }

    @Test
    void invalidOrUnavailablePathsCannotReplaceTheSavedConfiguration() throws Exception {
        settings.save(directory().toString(), admin.getId());
        StorageLocation original = settings.activeLocation();
        long count = locationCount();
        for (String path : Arrays.asList(null, "", "../relative", "smb://nas/share",
                ROOT.resolve("missing/nas").toString(), Files.writeString(ROOT.resolve("not-a-directory"), "data").toString())) {
            mvc.perform(put("/api/admin/storage").sessionAttr("USER_ID", admin.getId())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(new StorageSettingsController.PathRequest(path))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isNotEmpty());
            assertEquals(original, settings.activeLocation());
            assertEquals(count, locationCount());
        }
        assertFalse(Files.exists(ROOT.resolve("missing")));
    }

    @Test
    void newServiceInstancesRecoverActiveAndHistoricalLocationsEvenIfDefaultPathChanges() throws Exception {
        FileStorage.Stored legacyFile = storage.store(bytes("legacy"));
        Path first = directory(), second = directory();
        settings.save(first.toString(), admin.getId());
        FileStorage.Stored firstFile = storage.store(bytes("first NAS"));
        settings.save(second.toString(), admin.getId());
        FileStorage.Stored secondFile = storage.store(bytes("second NAS"));

        StorageSettingsService restarted = new StorageSettingsService(jdbc, ROOT.resolve("changed-default").toString(), audit);
        FileStorage reader = new FileStorage(restarted);
        assertEquals(second.toRealPath().toString(), restarted.get().path());
        assertEquals(ROOT.resolve("legacy"), restarted.legacyLocation().root());
        assertTrue(restarted.get().historicalPaths().contains(first.toRealPath().toString()));
        assertContent(reader, legacyFile, "legacy");
        assertContent(reader, firstFile, "first NAS");
        assertContent(reader, secondFile, "second NAS");

        settings.save(first.toString(), admin.getId());
        assertContent(reader, firstFile, "first NAS");
        assertContent(reader, secondFile, "second NAS");
    }

    @Test
    void savingSamePathKeepsItsIdentityAndRejectsMissingOriginalMarker() throws Exception {
        Path root = directory();
        settings.save(root.toString(), admin.getId());
        StorageLocation original = settings.activeLocation();
        long count = locationCount();
        settings.save(root.resolve(".").toString(), admin.getId());
        assertEquals(original, settings.activeLocation());
        assertEquals(count, locationCount());

        Files.delete(StoragePaths.marker(original));
        mvc.perform(request("PUT", root).sessionAttr("USER_ID", admin.getId()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("原存储标记不可用，请恢复 NAS 挂载及标记文件后重试"));
        assertEquals(original, settings.activeLocation());
        assertEquals(count, locationCount());
    }

    @Test
    void inheritedLegacyAndNasAttachmentsDownloadAndExportTogetherAfterSwitching() throws Exception {
        Asset asset = asset();
        upload(asset, "legacy.txt", "legacy bytes");
        AssetVersion first = versions.findOpenVersion(asset.getId()).orElseThrow();
        AssetFile legacyFile = files.findByAssetVersionIdOrderByRelativePath(first.getId()).get(0);
        assets.publish(asset.getId(), new CurrentUser(admin));
        versions.flush();
        AssetVersion draft = assets.newDraft(asset.getId(), new CurrentUser(admin));
        versions.flush();
        settings.save(directory().toString(), admin.getId());
        upload(asset, "nas.txt", "NAS bytes");
        List<AssetFile> currentFiles = files.findByAssetVersionIdOrderByRelativePath(draft.getId());
        assertEquals(2, currentFiles.size());

        mvc.perform(get("/api/assets/" + asset.getId() + "/files/" + legacyFile.getId()).sessionAttr("USER_ID", admin.getId()))
                .andExpect(status().isOk()).andExpect(content().string("legacy bytes"));
        for (AssetFile file : currentFiles) {
            mvc.perform(get("/api/assets/" + asset.getId() + "/files/" + file.getId()).sessionAttr("USER_ID", admin.getId()))
                    .andExpect(status().isOk()).andExpect(header().string("X-Content-Type-Options", "nosniff"));
        }
        byte[] download = mvc.perform(get("/api/assets/" + asset.getId() + "/files/download-all")
                        .param("versionId", draft.getId().toString()).sessionAttr("USER_ID", admin.getId()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertEquals(Map.of("legacy.txt", "legacy bytes", "nas.txt", "NAS bytes"), zipContents(download));

        // 在当前测试事务内执行流；真实 HTTP 流和已提交配置由浏览器集成验证覆盖。
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        exports.export(asset.getId(), draft.getVersionNo(), "flat", null, new CurrentUser(admin),
                new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/assets/export")).getBody().writeTo(out);
        Map<String, String> exported = zipContents(out.toByteArray());
        assertTrue(exported.containsKey("README.md"));
        assertEquals("legacy bytes", exported.get("files/legacy.txt"));
        assertEquals("NAS bytes", exported.get("files/nas.txt"));
    }

    @Test
    void unavailableNasRejectsUploadsAndAllDownloadRoutesWithoutLosingMetadata() throws Exception {
        settings.save(directory().toString(), admin.getId());
        Asset asset = asset();
        upload(asset, "guide.txt", "Guide");
        AssetVersion draft = versions.findOpenVersion(asset.getId()).orElseThrow();
        AssetFile file = files.findByAssetVersionIdOrderByRelativePath(draft.getId()).get(0);
        Files.delete(StoragePaths.marker(settings.activeLocation()));

        mvc.perform(multipart("/api/assets/" + asset.getId() + "/files")
                        .file(new MockMultipartFile("file", "another.txt", "text/plain", "Another".getBytes(StandardCharsets.UTF_8)))
                        .sessionAttr("USER_ID", admin.getId()))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.message").isNotEmpty());
        assertEquals(1, files.findByAssetVersionIdOrderByRelativePath(draft.getId()).size());
        for (String route : List.of("/files/" + file.getId(), "/files/download-all", "/export?versionNo=1")) {
            mvc.perform(get("/api/assets/" + asset.getId() + route).sessionAttr("USER_ID", admin.getId()))
                    .andExpect(status().isServiceUnavailable());
        }
    }

    @Test
    void missingAttachmentCannotSilentlyProduceAnIncompleteZip() throws Exception {
        settings.save(directory().toString(), admin.getId());
        Asset asset = asset();
        upload(asset, "guide.txt", "Guide");
        AssetVersion draft = versions.findOpenVersion(asset.getId()).orElseThrow();
        AssetFile file = files.findByAssetVersionIdOrderByRelativePath(draft.getId()).get(0);
        storage.delete(file.getStorageKey());
        for (String route : List.of("/files/download-all", "/export?versionNo=1")) {
            mvc.perform(get("/api/assets/" + asset.getId() + route).sessionAttr("USER_ID", admin.getId()))
                    .andExpect(status().isNotFound());
        }
    }

    private MockHttpServletRequestBuilder request(String method, Path path) throws Exception {
        if (method.equals("GET")) return get("/api/admin/storage");
        return (method.equals("PUT") ? put("/api/admin/storage") : post("/api/admin/storage/test"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new StorageSettingsController.PathRequest(path.toString())));
    }

    private User user(User.Role role) {
        return users.saveAndFlush(new User("nas-test-" + UUID.randomUUID(), "NAS test",
                "$2a$10$9d4.jHhtRtqaGWqUaN/hjO4w8qDcyY0jtjLh.sVJuuzkZ0hrogVvm", role));
    }

    private Asset asset() {
        Asset asset = assets.create(new AssetService.CreateRequest(Asset.Type.RULE, "Storage Test", "nas-" + UUID.randomUUID(),
                null, null, null, Asset.Scope.ORGANIZATION, null), new CurrentUser(admin));
        versions.flush();
        return asset;
    }

    private void upload(Asset asset, String name, String contents) throws Exception {
        mvc.perform(multipart("/api/assets/" + asset.getId() + "/files")
                        .file(new MockMultipartFile("file", name, "text/plain", contents.getBytes(StandardCharsets.UTF_8)))
                        .sessionAttr("USER_ID", admin.getId())).andExpect(status().isCreated());
    }

    private long locationCount() {
        return jdbc.queryForObject("SELECT count(*) FROM attachment_storage_locations", Long.class);
    }

    private Path directory() throws IOException {
        return Files.createDirectory(ROOT.resolve(UUID.randomUUID().toString()));
    }

    private ByteArrayInputStream bytes(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    private void assertContent(FileStorage reader, FileStorage.Stored file, String expected) throws IOException {
        try (InputStream in = reader.open(file.storageKey())) {
            assertEquals(expected, new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private Map<String, String> zipContents(byte[] bytes) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                result.put(entry.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private static Path temporaryRoot() {
        try { return Files.createTempDirectory("nas-settings-test-"); }
        catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }
}
