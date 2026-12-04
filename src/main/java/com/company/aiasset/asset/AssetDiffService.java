package com.company.aiasset.asset;

import com.company.aiasset.rule.RuleItemDto;
import com.company.aiasset.rule.RuleItemRepository;
import com.company.aiasset.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class AssetDiffService {
    private final AssetService assets;
    private final AssetFileRepository files;
    private final RuleItemRepository rules;

    public AssetDiffService(AssetService assets, AssetFileRepository files, RuleItemRepository rules) {
        this.assets = assets;
        this.files = files;
        this.rules = rules;
    }

    public record Change<T>(String key, String change, T before, T after) {}
    public record FileContent(String relativePath, String contentHash, long sizeBytes) {}
    public record Diff(int fromVersion, int toVersion, String fromBody, String toBody,
                       List<Change<FileContent>> files, List<Change<RuleItemDto>> ruleItems) {}

    @Transactional(readOnly = true)
    public Diff compare(UUID id, int from, int to, CurrentUser current) {
        Asset asset = assets.mustFind(id);
        var first = readable(asset, from, current);
        var second = readable(asset, to, current);
        return new Diff(from, to, first.getBody(), second.getBody(),
                changes(fileContents(first), fileContents(second), FileContent::relativePath, FileContent::contentHash),
                changes(ruleContents(first), ruleContents(second), RuleItemDto::ruleKey, Function.identity()));
    }

    AssetVersion readable(Asset asset, int number, CurrentUser current) {
        if (current != null && (!current.apiToken() || current.canReadPublishedAssets() || current.canAuthor())) {
            return assets.displayVersions(asset, number, current).shown();
        }
        if (current == null && !asset.isArchived()) {
            return assets.versionsOf(asset.getId()).stream().filter(version -> version.getVersionNo() == number
                    && version.getStatus() == AssetVersion.Status.PUBLISHED).findFirst().orElseThrow(AssetDiffService::missing);
        }
        throw missing();
    }

    private List<FileContent> fileContents(AssetVersion version) {
        return files.findByAssetVersionIdOrderByRelativePath(version.getId()).stream()
                .map(file -> new FileContent(file.getRelativePath(), file.getContentHash(), file.getSizeBytes())).toList();
    }

    private List<RuleItemDto> ruleContents(AssetVersion version) {
        return rules.findByAssetVersionIdOrderBySortOrderAscRuleKeyAsc(version.getId()).stream().map(RuleItemDto::of).toList();
    }

    private static <T> List<Change<T>> changes(List<T> before, List<T> after, Function<T, String> key,
                                                Function<T, ?> signature) {
        Map<String, T> old = before.stream().collect(Collectors.toMap(key, Function.identity()));
        Map<String, T> current = after.stream().collect(Collectors.toMap(key, Function.identity()));
        Set<String> keys = new TreeSet<>(old.keySet());
        keys.addAll(current.keySet());
        List<Change<T>> changes = new ArrayList<>();
        for (String item : keys) {
            T previous = old.get(item);
            T next = current.get(item);
            if (previous == null) changes.add(new Change<>(item, "ADDED", null, next));
            else if (next == null) changes.add(new Change<>(item, "REMOVED", previous, null));
            else if (!Objects.equals(signature.apply(previous), signature.apply(next))) {
                changes.add(new Change<>(item, "MODIFIED", previous, next));
            }
        }
        return changes;
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "没有可读取的版本");
    }
}
