package com.company.aiasset.project;

import java.util.List;

public record MergedRulesDto(List<MergedRuleItemDto> rules, int orgCount, int techStackCount,
                             int projectCount, int mergedCount) {}
