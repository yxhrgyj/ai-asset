package com.company.aiasset.rule;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class RuleMarkdownParser {
    private static final Pattern HEADING = Pattern.compile("^ {0,3}##[ \\t]+\\[([^]]*)][ \\t]*(.*)$");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})(.*)$");
    private static final Pattern METADATA = Pattern.compile("^\\s*<!--\\s*((?:level|globs)\\s*:.*?)\\s*-->\\s*$");

    private RuleMarkdownParser() {}

    public static List<RuleItemDto> parse(String markdown) {
        if (markdown == null) return List.of();
        List<RuleItemDto> rules = new ArrayList<>();
        List<String> body = new ArrayList<>();
        String key = null;
        String title = null;
        String openFence = null;
        for (String line : markdown.lines().toList()) {
            Matcher heading = HEADING.matcher(line);
            if (openFence == null && heading.matches()) {
                if (key != null) rules.add(section(key, title, body, rules.size()));
                key = heading.group(1);
                title = heading.group(2);
                body.clear();
            } else if (key != null) {
                body.add(line);
            }

            Matcher fence = FENCE.matcher(line);
            if (fence.matches()) {
                String marker = fence.group(1);
                if (openFence == null) {
                    openFence = marker;
                } else if (marker.charAt(0) == openFence.charAt(0) && marker.length() >= openFence.length()
                        && fence.group(2).isBlank()) {
                    openFence = null;
                }
            }
        }
        if (key != null) rules.add(section(key, title, body, rules.size()));
        return List.copyOf(rules);
    }

    private static RuleItemDto section(String key, String title, List<String> body, int order) {
        RuleItem.RuleLevel level = RuleItem.RuleLevel.RECOMMENDED;
        List<String> globs = List.of();
        int start = 0;
        int end = body.size();
        while (start < end && body.get(start).isBlank()) start++;
        while (end > start && body.get(end - 1).isBlank()) end--;
        if (start < end) {
            Matcher metadata = METADATA.matcher(body.get(start));
            if (metadata.matches()) {
                for (String part : metadata.group(1).split(";")) {
                    String[] field = part.strip().split(":", 2);
                    if (field.length != 2) continue;
                    if (field[0].strip().equals("level")) {
                        try {
                            level = RuleItem.RuleLevel.valueOf(field[1].strip().toUpperCase(Locale.ROOT));
                        } catch (IllegalArgumentException error) {
                            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "规则 " + key + " 的 level 无效");
                        }
                    } else if (field[0].strip().equals("globs")) {
                        globs = Arrays.stream(field[1].split(",(?![^{}]*\\})(?![^\\[\\]]*\\])"))
                                .map(String::strip).filter(glob -> !glob.isEmpty()).toList();
                    }
                }
                start++;
                while (start < end && body.get(start).isBlank()) start++;
            }
        }
        return new RuleItemDto(key, title, String.join("\n", body.subList(start, end)), level, globs, order);
    }

    public static String render(List<RuleItemDto> rules) {
        return rules.stream().map(rule -> {
            String globs = rule.pathGlobs().isEmpty() ? "" : "; globs: " + String.join(", ", rule.pathGlobs());
            return "## [" + rule.ruleKey() + "] " + rule.title() + "\n"
                    + "<!-- level: " + rule.level() + globs + " -->\n"
                    + rule.body() + "\n";
        }).collect(Collectors.joining("\n"));
    }
}
