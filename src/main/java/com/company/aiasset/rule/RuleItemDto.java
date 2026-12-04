package com.company.aiasset.rule;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

public record RuleItemDto(String ruleKey, String title, String body, RuleItem.RuleLevel level,
                          List<String> pathGlobs, Integer sortOrder) {

    public static RuleItemDto of(RuleItem item) {
        List<String> globs = item.getPathGlobs() == null ? List.of()
                : Arrays.stream(item.getPathGlobs()).filter(Objects::nonNull).toList();
        return new RuleItemDto(item.getRuleKey(), item.getTitle(), item.getBody(),
                item.getLevel(), globs, item.getSortOrder());
    }
}
