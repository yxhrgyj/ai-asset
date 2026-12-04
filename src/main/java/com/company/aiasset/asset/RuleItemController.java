package com.company.aiasset.asset;

import com.company.aiasset.rule.RuleItem;
import com.company.aiasset.rule.RuleItemDto;
import com.company.aiasset.rule.RuleItemRepository;
import com.company.aiasset.rule.RuleMarkdownParser;
import com.company.aiasset.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/assets/{assetId}")
public class RuleItemController {
    private static final Pattern RULE_KEY = Pattern.compile("^[a-z0-9]+(\\.[a-z0-9-]+)+$");
    private final AssetService assets;
    private final AssetVersionRepository versions;
    private final RuleItemRepository items;

    public RuleItemController(AssetService assets, AssetVersionRepository versions, RuleItemRepository items) {
        this.assets = assets;
        this.versions = versions;
        this.items = items;
    }

    @GetMapping("/rule-items")
    public List<RuleItemDto> list(@PathVariable UUID assetId,
                                  @RequestParam(required = false) Integer versionNo, CurrentUser current) {
        Asset asset = assets.mustFind(assetId);
        AssetVersion version = assets.displayVersions(asset, versionNo, current).shown();
        if (version == null || asset.getType() != Asset.Type.RULE) return List.of();
        return items.findByAssetVersionIdOrderBySortOrderAscRuleKeyAsc(version.getId()).stream()
                .map(RuleItemDto::of).toList();
    }

    @PutMapping("/draft/rule-items")
    @Transactional
    public List<RuleItemDto> replace(@PathVariable UUID assetId, @RequestBody List<RuleItemDto> request,
                                     CurrentUser current) {
        AssetVersion draft = draft(assetId, current);
        return replaceItems(draft.getId(), normalize(request));
    }

    @PostMapping("/draft/parse-rules")
    @Transactional
    public List<RuleItemDto> parse(@PathVariable UUID assetId, @RequestParam(defaultValue = "false") boolean apply,
                                   CurrentUser current) {
        AssetVersion draft = draft(assetId, current);
        List<RuleItemDto> parsed = normalize(RuleMarkdownParser.parse(draft.getBody()));
        if (!apply) return parsed;
        if (parsed.isEmpty()) throw bad("草稿正文没有识别到结构化规则");
        return replaceItems(draft.getId(), parsed);
    }

    private AssetVersion draft(UUID assetId, CurrentUser current) {
        Asset asset = assets.findForUpdate(assetId);
        assets.requireOwnerOrAdmin(asset, current);
        if (asset.getType() != Asset.Type.RULE) throw bad("仅 RULE 资产支持结构化规则");
        return versions.findOpenVersion(assetId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "当前没有可编辑的草稿"));
    }

    private List<RuleItemDto> replaceItems(UUID versionId, List<RuleItemDto> rules) {
        items.deleteForVersion(versionId);
        List<RuleItem> replacements = rules.stream().map(rule -> {
            RuleItem item = new RuleItem();
            item.setAssetVersionId(versionId);
            item.setRuleKey(rule.ruleKey());
            item.setTitle(rule.title());
            item.setBody(rule.body());
            item.setLevel(rule.level());
            item.setPathGlobs(rule.pathGlobs().toArray(String[]::new));
            item.setSortOrder(rule.sortOrder());
            return item;
        }).toList();
        items.saveAll(replacements);
        return rules;
    }

    private static List<RuleItemDto> normalize(List<RuleItemDto> request) {
        Set<String> keys = new HashSet<>();
        List<RuleItemDto> rules = new ArrayList<>();
        for (RuleItemDto item : request) {
            if (item == null || item.ruleKey() == null || !RULE_KEY.matcher(item.ruleKey()).matches()) {
                throw bad("ruleKey 必须符合字母数字与点分段的规则键格式");
            }
            if (!keys.add(item.ruleKey())) throw bad("ruleKey 不得重复：" + item.ruleKey());
            if (item.title() == null || item.title().isBlank() || item.body() == null || item.body().isBlank()
                    || item.level() == null) {
                throw bad("规则标题、正文和级别不能为空：" + item.ruleKey());
            }
            List<String> globs = item.pathGlobs() == null ? List.of()
                    : item.pathGlobs().stream().filter(Objects::nonNull).map(String::strip)
                            .filter(glob -> !glob.isEmpty()).toList();
            rules.add(new RuleItemDto(item.ruleKey(), item.title().strip(), item.body(), item.level(),
                    globs, item.sortOrder() == null ? rules.size() : item.sortOrder()));
        }
        rules.sort(Comparator.comparing(RuleItemDto::sortOrder).thenComparing(RuleItemDto::ruleKey));
        return List.copyOf(rules);
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
