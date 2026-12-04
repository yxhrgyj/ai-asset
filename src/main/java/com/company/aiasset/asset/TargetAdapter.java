package com.company.aiasset.asset;

import com.company.aiasset.project.MergedRuleItemDto;
import com.company.aiasset.project.ProjectBundleService;
import com.company.aiasset.rule.ProjectRuleMarkdown;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

interface TargetAdapter {
    TargetAdapter TRAE = new MarkdownTarget("trae", ".trae/skills/", ".trae/rules/project_rules.md",
            ".trae/rules/", ".trae/mcp.json");
    TargetAdapter CLAUDE = new MarkdownTarget("claude", ".claude/skills/", "CLAUDE.md", null, ".mcp.json");
    TargetAdapter CURSOR = new CursorTarget();
    TargetAdapter GENERIC = new MarkdownTarget("generic", ".agents/skills/", "AGENTS.md", null, "mcp.json");

    String id();
    String skillRoot();
    String rulePath(String slug);
    String mcpPath();
    Map<String, String> projectRules(ProjectBundleService.Snapshot snapshot);

    default String ruleText(String description, List<String> globs, boolean alwaysApply, String markdown) {
        return markdown;
    }

    record MarkdownTarget(String id, String skillRoot, String projectRulePath,
                          String individualRulesRoot, String mcpPath) implements TargetAdapter {
        @Override
        public String rulePath(String slug) {
            return individualRulesRoot == null ? projectRulePath : individualRulesRoot + slug + ".md";
        }

        @Override
        public Map<String, String> projectRules(ProjectBundleService.Snapshot snapshot) {
            String markdown = "trae".equals(id) ? snapshot.traeRulesMarkdown()
                    : ProjectRuleMarkdown.render(snapshot.manifest().projectSlug(), id, snapshot.rules().dto().rules());
            return Map.of(projectRulePath, markdown);
        }
    }

    final class CursorTarget implements TargetAdapter {
        @Override public String id() { return "cursor"; }
        @Override public String skillRoot() { return ".cursor/skills/"; }
        @Override public String rulePath(String slug) { return ".cursor/rules/" + slug + ".mdc"; }
        @Override public String mcpPath() { return ".cursor/mcp.json"; }

        @Override
        public String ruleText(String description, List<String> globs, boolean alwaysApply, String markdown) {
            return "---\ndescription: " + ExportMarkdown.yaml(description)
                    + "\nglobs: " + ExportMarkdown.yaml(String.join(",", globs))
                    + "\nalwaysApply: " + alwaysApply + "\n---\n\n" + markdown;
        }

        @Override
        public Map<String, String> projectRules(ProjectBundleService.Snapshot snapshot) {
            Map<List<String>, List<MergedRuleItemDto>> scopes = new LinkedHashMap<>();
            for (MergedRuleItemDto rule : snapshot.rules().dto().rules()) {
                scopes.computeIfAbsent(rule.pathGlobs(), key -> new ArrayList<>()).add(rule);
            }
            Map<String, String> files = new LinkedHashMap<>();
            for (var group : scopes.entrySet()) {
                List<String> globs = group.getKey();
                String path = globs.isEmpty() ? rulePath("project_rules")
                        : rulePath("project_rules-" + AssetService.sha256(String.join("\0", globs)).substring(0, 16));
                StringBuilder markdown = new StringBuilder();
                int number = 1;
                for (MergedRuleItemDto rule : group.getValue()) {
                    ProjectRuleMarkdown.appendRule(markdown, (number++) + ". ", rule);
                }
                files.put(path, ruleText("项目 AI 编码规则（" + snapshot.manifest().projectSlug() + "）",
                        globs, globs.isEmpty(), markdown.toString()));
            }
            return files;
        }
    }
}
