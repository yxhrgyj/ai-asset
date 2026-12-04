package com.company.aiasset.project;

import com.company.aiasset.asset.Asset;
import com.company.aiasset.rule.RuleItem;

import java.util.List;
import java.util.UUID;

public record MergedRuleItemDto(String ruleKey, String title, String body, RuleItem.RuleLevel level,
                                List<String> pathGlobs, int sortOrder, Asset.Scope sourceScope,
                                UUID sourceAssetId, String sourceAssetSlug, String sourceAssetName,
                                UUID sourceVersionId, int sourceVersionNo, List<Asset.Scope> overriddenScopes) {}
