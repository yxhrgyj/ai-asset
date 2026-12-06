# 数科院 AI 资产平台 · 首批种子资产包（Seed Asset Pack）

本目录包含面向 **TRAE + 驾驭工程（Harness Engineering）+ 轻量 SDD** 的 8 项开箱即用种子资产，已全部对齐平台 `RuleMarkdownParser`、`SKILL.md` frontmatter 与发布安全扫描规则（零误报）。

## 资产清单

| # | 资产类型 | 路径 | 标识（slug） | 定位 |
|---|---|---|---|---|
| 1 | `RULE` (`ORGANIZATION`) | `rules/org-engineering-baseline.md` | `org-engineering-baseline` | 全院工程安全红线（默认对所有项目生效） |
| 2 | `RULE` (`TECH_STACK`: `spring-boot`) | `rules/tech-java-spring.md` | `tech-java-spring` | Java / Spring Boot 后端规范 |
| 3 | `RULE` (`TECH_STACK`: `vue3`) | `rules/tech-vue3-ts.md` | `tech-vue3-ts` | Vue 3 / TypeScript 前端规范 |
| 4 | `SKILL` | `skills/sdd-spec-writer/` | `sdd-spec-writer` | 轻量 SDD 规格编写技能（附 `templates/light-spec.md`） |
| 5 | `SKILL` | `skills/sdd-slice-implementer/` | `sdd-slice-implementer` | 按 Spec 分 Slice 实施技能（附 `templates/slice-checklist.md`） |
| 6 | `SKILL` | `skills/sdd-verify-and-review/` | `sdd-verify-and-review` | 驾驭工程自检验收技能（附 `scripts/pre-commit-check.mjs`） |
| 7 | `MCP_CONFIG` | `mcp/trae-company-mcp.json` | `trae-company-mcp` | 团队标准 TRAE MCP 接入模板 |
| 8 | `DOCUMENT` | `docs/sdd-harness-handbook.md` | `sdd-harness-handbook` | 组织级 TRAE 驾驭工程与轻量 SDD 实战手册 |

## 一键上架指南（3 分钟完成）

### 1. 生成具备发布权限的 PAT 并登录 CLI
在后台 `/admin/tokens` 创建勾选全部 4 项权限（含 `资产发布`）的 PAT，然后在终端运行：
```powershell
cd cli; npm link; cd ..
ai-asset login --url http://127.0.0.1:8080 --token <你的PAT>
```

### 2. 用 CLI 一键发布 3 套规则 + 3 套 SDD 技能（全自动解析 `rule_items` 并上传随附模板/脚本）
```powershell
ai-asset publish seed-assets/rules/org-engineering-baseline.md --type RULE --publish
ai-asset publish seed-assets/rules/tech-java-spring.md --type RULE --publish
ai-asset publish seed-assets/rules/tech-vue3-ts.md --type RULE --publish

ai-asset publish seed-assets/skills/sdd-spec-writer --type SKILL --publish
ai-asset publish seed-assets/skills/sdd-slice-implementer --type SKILL --publish
ai-asset publish seed-assets/skills/sdd-verify-and-review --type SKILL --publish
```

### 3. 在管理后台补充上架 MCP 配置与手册文档
- 新建 `MCP_CONFIG` 资产（slug: `trae-company-mcp`），粘贴 `seed-assets/mcp/trae-company-mcp.json` 内容并发布；
- 新建 `DOCUMENT` 资产（slug: `sdd-harness-handbook`），粘贴 `seed-assets/docs/sdd-harness-handbook.md` 内容并发布。

### 4. 创建 1 个标杆试点项目并绑定套件
在 `/admin/projects` 新建试点项目（技术栈填 `spring-boot`、`vue3`），在“项目套件”面板绑定上述 3 个 `SKILL` + `trae-company-mcp` + `sdd-harness-handbook`。然后任意成员在本地项目目录执行：
```powershell
ai-asset sync --project <你的项目slug> --target trae
```
即可 10 秒装配完整 `.trae/` 驾驭工程环境。
