package com.company.aiasset.asset;

import com.company.aiasset.audit.AuditLogService;
import com.company.aiasset.rule.RuleItem;
import com.company.aiasset.storage.FileStorage;
import com.company.aiasset.storage.UploadPolicy;
import com.company.aiasset.security.CurrentUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class AssetSecurityScanner {
    private static final Pattern PRIVATE_KEY = Pattern.compile("-----BEGIN (?:(?:RSA|EC|OPENSSH|DSA|ENCRYPTED) )?PRIVATE KEY-----");
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)(?:\\b(?:api[_-]?key|password|secret|token)[\"']?\\s*[:=]\\s*[\"']?|\\bbearer\\s+)([a-z0-9_./+@=%!-]+)");
    private static final Pattern KNOWN_CREDENTIAL = Pattern.compile(
            "(?<![\\w.<{%-])(?:AKIA[A-Z0-9]{16}|eyJ[\\w-]{3,}\\.[\\w-]+\\.[\\w-]+|sk-[\\w-]{16,}|aia_[\\w-]{43})(?![\\w>}-])");
    private static final Pattern REFERENCE_OR_PLACEHOLDER = Pattern.compile(
            "(?i)(?:process\\.env(?:\\..*)?|os\\.(?:environ|getenv)(?:\\..*)?|system\\.getenv|"
                    + ".*replace[_-]?me.*|your[_-].*|example.*|x+|placeholder.*|test.*|dummy.*|"
                    + "changeme|redacted|none|null|string|number|boolean|text|uuid)");
    private static final Pattern LOWERCASE = Pattern.compile("[a-z]");
    private static final Pattern UPPERCASE = Pattern.compile("[A-Z]");
    private static final Pattern DIGIT = Pattern.compile("[0-9]");
    private static final Pattern SYMBOL = Pattern.compile("[^A-Za-z0-9]");
    private static final Pattern DANGEROUS = Pattern.compile("(?i)(?:\\b(?:curl|wget)\\b[^|]*\\|\\s*(?:sudo\\s+)?(?:ba|z|da)?sh\\b|\\brm\\s+-[rfRF]+\\s+/\\*?(?:\\s|$)|/dev/tcp/)");
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s<>\"'\\x60)]+");
    private static final Pattern PUBLIC_IP = Pattern.compile("(?<![\\w.])(?:\\d{1,3}\\.){3}\\d{1,3}(?![\\w.])");
    private static final int FILE_LIMIT = 10 * 1024 * 1024;
    private final FileStorage storage;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AuditLogService audit;
    private final List<String> allowedHosts;

    public AssetSecurityScanner(FileStorage storage, JdbcTemplate jdbc, ObjectMapper json, AuditLogService audit,
                                @Value("${app.security.scan-allowed-hosts:}") String allowedHosts) {
        this.storage = storage;
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
        this.allowedHosts = Arrays.stream(allowedHosts.split(",")).map(String::strip)
                .filter(host -> !host.isEmpty()).map(host -> host.toLowerCase(Locale.ROOT)).toList();
    }

    public record Finding(String severity, String ruleId, String filePath, int line, String message) {}
    public record Report(String result, List<Finding> findings) {}

    static final class Blocked extends RuntimeException {
        private final Report report;
        Blocked(Report report) { super("发布被安全扫描阻止"); this.report = report; }
        Report report() { return report; }
    }

    Report scan(AssetVersion version, List<RuleItem> rules, List<AssetFile> files) {
        List<Finding> findings = new ArrayList<>();
        inspect("正文", version.getBody(), findings);
        for (RuleItem rule : rules) inspect("规则/" + rule.getRuleKey(), rule.getBody(), findings);
        for (AssetFile file : files) inspectFile(file, findings);
        String result = findings.stream().anyMatch(finding -> finding.severity().equals("BLOCK")) ? "BLOCK"
                : findings.isEmpty() ? "PASS" : "WARN";
        return new Report(result, List.copyOf(findings));
    }

    void record(AssetVersion version, Report report, CurrentUser actor, boolean publishing) {
        try {
            jdbc.update("INSERT INTO asset_security_scans(asset_version_id,result,findings,scanned_at) VALUES (?,?,?::jsonb,clock_timestamp())",
                    version.getId(), report.result(), json.writeValueAsString(report.findings()));
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("无法保存扫描结果", error);
        }
        if (publishing && report.result().equals("BLOCK")) {
            audit.append(actor.user().getId(), "SECURITY_SCAN_BLOCK", "ASSET", version.getAssetId(),
                    Map.of("assetVersionId", version.getId(), "findingCount", report.findings().size()));
            throw new Blocked(report);
        }
    }

    Report latest(UUID versionId) {
        return jdbc.query("""
                SELECT result, findings FROM asset_security_scans WHERE asset_version_id=?
                ORDER BY scanned_at DESC, id DESC LIMIT 1
                """, (rs, index) -> {
            try {
                return new Report(rs.getString(1), json.readerForListOf(Finding.class).readValue(rs.getString(2)));
            } catch (JsonProcessingException error) {
                throw new IllegalStateException("无法读取扫描结果", error);
            }
        }, versionId).stream().findFirst().orElse(null);
    }

    private void inspectFile(AssetFile file, List<Finding> findings) {
        String path = file.getRelativePath();
        if (file.getTextContent() != null) {
            inspect(path, file.getTextContent(), findings);
            return;
        }
        boolean zip = path.toLowerCase(Locale.ROOT).endsWith(".zip");
        if (!zip && !file.getMimeType().startsWith("text/") && !UploadPolicy.isTextPath(path)
                && !Set.of("application/json", "application/xml", "application/yaml", "application/javascript")
                        .contains(file.getMimeType())) return;
        try (InputStream input = storage.open(file.getStorageKey())) {
            if (zip) {
                try (var archive = new ZipArchiveInputStream(input)) {
                    int count = 0;
                    long total = 0;
                    for (var entry = archive.getNextEntry(); entry != null; entry = archive.getNextEntry()) {
                        byte[] bytes = limitedRead(archive);
                        total += bytes.length;
                        if (++count > 200 || total > 50L * 1024 * 1024) throw new IOException("archive limit");
                        if (!entry.isDirectory() && UploadPolicy.isTextPath(entry.getName())) {
                            inspect(path + "!/" + entry.getName(), decode(bytes), findings);
                        }
                    }
                }
            } else {
                inspect(path, decode(limitedRead(input)), findings);
            }
        } catch (IOException | ResponseStatusException error) {
            add(findings, "BLOCK", "unreadable-attachment", path, 1, "附件无法完整扫描，请检查文件或存储连接");
        }
    }

    private static byte[] limitedRead(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(FILE_LIMIT + 1);
        if (bytes.length > FILE_LIMIT) throw new IOException("file limit");
        return bytes;
    }

    private static String decode(byte[] bytes) throws IOException {
        var encoding = bytes.length >= 2 && ((bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xfe)
                || (bytes[0] == (byte) 0xfe && bytes[1] == (byte) 0xff))
                ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8;
        return encoding.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    }

    private void inspect(String path, String body, List<Finding> findings) {
        if (body == null) return;
        int line = 0;
        for (String value : (Iterable<String>) body.lines()::iterator) {
            line++;
            if (PRIVATE_KEY.matcher(value).find()) add(findings, "BLOCK", "private-key", path, line, "包含私钥标记");
            if (containsCredential(value)) {
                add(findings, "BLOCK", "credential", path, line, "疑似硬编码凭据，请改用环境变量");
            }
            if (DANGEROUS.matcher(value).find()) add(findings, "BLOCK", "unsafe-command", path, line, "包含高危命令模式");
            var urls = URL.matcher(value);
            boolean external = false;
            while (urls.find() && !external) {
                try {
                    String host = URI.create(urls.group()).getHost();
                    external = host != null && external(host);
                } catch (IllegalArgumentException ignored) { }
            }
            var addresses = PUBLIC_IP.matcher(value);
            while (!external && addresses.find()) external = external(addresses.group());
            if (external) add(findings, "WARN", "external-address", path, line, "包含外部地址，请核对访问范围");
        }
    }

    private boolean external(String hostname) {
        String host = hostname.toLowerCase(Locale.ROOT);
        if (allowedHosts.stream().anyMatch(value -> host.equals(value) || host.endsWith("." + value))) return false;
        if (PUBLIC_IP.matcher(host).matches()) return isPublicIp(host);
        return !host.equals("localhost") && !host.equals("[::1]") && !host.endsWith(".invalid") && !host.endsWith(".example");
    }

    private static boolean isPublicIp(String address) {
        int[] octets = Arrays.stream(address.split("\\.")).mapToInt(Integer::parseInt).toArray();
        if (Arrays.stream(octets).anyMatch(n -> n > 255)) return false;
        int first = octets[0], second = octets[1];
        return first > 0 && first < 224 && first != 10 && first != 127 &&
                !(first == 192 && second == 168) && !(first == 172 && second >= 16 && second <= 31) &&
                !(first == 169 && second == 254);
    }

    private static boolean containsCredential(String value) {
        var known = KNOWN_CREDENTIAL.matcher(value);
        while (known.find()) {
            if (!REFERENCE_OR_PLACEHOLDER.matcher(known.group()).matches()) return true;
        }
        var matches = CREDENTIAL.matcher(value);
        while (matches.find()) {
            String candidate = matches.group(1);
            if (candidate.length() < 16 || REFERENCE_OR_PLACEHOLDER.matcher(candidate).matches()) continue;
            int characterClasses = 0;
            for (Pattern characterClass : List.of(LOWERCASE, UPPERCASE, DIGIT, SYMBOL)) {
                if (characterClass.matcher(candidate).find()) characterClasses++;
            }
            if (characterClasses >= 3) return true;
        }
        return false;
    }

    private static void add(List<Finding> findings, String severity, String rule, String path, int line, String message) {
        if (findings.size() < 200) {
            findings.add(new Finding(severity, rule, path, line, message));
        } else if (severity.equals("BLOCK") && findings.stream().noneMatch(item -> item.severity().equals("BLOCK"))) {
            findings.set(findings.size() - 1, new Finding(severity, rule, path, line, message));
        }
    }
}
