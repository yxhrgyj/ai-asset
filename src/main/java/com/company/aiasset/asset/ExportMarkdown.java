package com.company.aiasset.asset;

import java.util.Locale;

final class ExportMarkdown {
    private ExportMarkdown() {}

    static String legacyHeader(Asset asset, AssetVersion version) {
        StringBuilder markdown = new StringBuilder("<!-- 来自团队 AI 资产库 -->\n");
        markdown.append("<!-- 资产：").append(asset.getName()).append("（").append(asset.getSlug()).append("） -->\n")
                .append("<!-- 版本：v").append(version.getVersionNo())
                .append("　状态：").append(version.getStatus()).append(" -->\n");
        if (version.getContentHash() != null) {
            markdown.append("<!-- 内容哈希：").append(shortHash(version.getContentHash(), 16)).append(" -->\n");
        }
        return markdown.append("<!-- 修改请回到平台发新版本，本地改动不会同步 -->\n\n").toString();
    }

    static String provenance(Asset asset, AssetVersion version) {
        String hash = version.getContentHash() == null ? "" : " | hash: " + shortHash(version.getContentHash(), 16);
        String slug = asset.getSlug().replace("--", "- -").replaceAll("\\R", " ");
        return "<!-- 来自团队 AI 资产库 | slug: " + slug + " | version: v"
                + version.getVersionNo() + hash + " -->\n\n";
    }

    static String skillFrontmatter(Asset asset, boolean flat) {
        StringBuilder name = new StringBuilder();
        for (char c : asset.getSlug().toLowerCase(Locale.ROOT).toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-') {
                name.append(c);
            } else if (!name.isEmpty() && name.charAt(name.length() - 1) != '-') {
                name.append('-');
            }
        }
        String safeName = name.isEmpty() ? "skill" : name.toString();
        return "---\nname: " + (flat ? safeName : yaml(safeName)) + "\ndescription: " + yaml(description(asset))
                + "\n---\n\n";
    }

    static String description(Asset asset) {
        return asset.getSummary() != null && !asset.getSummary().isBlank() ? asset.getSummary() : asset.getName();
    }

    /** 保留扁平 ZIP 的双引号标量规则，并对 YAML 特殊控制字符进行转义。 */
    static String yaml(String value) {
        String flat = value.replace("\r", " ").replace("\n", " ").trim();
        StringBuilder scalar = new StringBuilder("\"");
        for (char c : flat.toCharArray()) {
            if (c == '"' || c == '\\') {
                scalar.append('\\').append(c);
            } else if (c == '\t') {
                scalar.append("\\t");
            } else if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') {
                scalar.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            } else {
                scalar.append(c);
            }
        }
        return scalar.append('"').toString();
    }

    private static String shortHash(String hash, int length) {
        return hash.substring(0, Math.min(length, hash.length()));
    }
}
