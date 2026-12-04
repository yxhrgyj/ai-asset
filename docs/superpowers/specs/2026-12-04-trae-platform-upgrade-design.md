# AI 资产管理平台升级设计文档（TRAE 优先 + CLI/MCP 分发 + 规则治理闭环）

- **文档日期**：2026-12-04
- **适用仓库**：`ai-asset`（Spring Boot 3.3.5 / Java 21 + PostgreSQL 16 + Vue 3 / TypeScript）
- **目标执行方**：Codex / 研发工程师（可直接按本文档第 8 节的 Task Slices 分阶段编码与测试验收）
- **核心目标**：将平台从“Web 静态文档/压缩包下载站”升级为 **面向 TRAE（兼顾 Claude Code / Cursor / 通用 `AGENTS.md`）的企业级 AI 研发资产分发与治理平台**。

---

## 1. 背景、现状诊断与设计原则

### 1.1 代码库现状与已确认的断链问题

基于当前主干代码（基线提交 `61aff09`，Flyway 已应用至 `V9__attachment_storage_settings.sql`），平台已完成门户、后台、版本不可变约束、NAS 存储与上传安全校验，但存在 5 处关键断层，导致难以在团队日常研发中高频落地：

| # | 断层领域 | 当前代码事实（精准定位） | 造成的问题 |
|---|---|---|---|
| 1 | **消费路径摩擦极大** | 仅支持浏览器 Session Cookie 访问 `/api/**`（`SecurityConfig.java`），导出仅提供网页下载 ZIP（`AssetExportController.java`），且仅硬编码适配 Claude Code `SKILL.md` | 使用 TRAE 的研发必须切出 IDE → 登录网页 → 下载 ZIP → 手动解压复制到 `.trae/`，复用成本高于自己手写 |
| 2 | **三层规则合并引擎半断链** | 数据库有 `rule_items` 表，后端有 `RuleMergeService.java`，但**全项目没有任何创建/编辑 `rule_items` 的 Controller 和前端页面**（仅 `TestDataController.java` 写入过测试数据）；且 `AssetService.newDraft()`（`AssetService.java:153-182`）只拷贝了 `body` 和 `asset_files`，**漏拷贝了 `rule_items`** | 真实用户创建的 `RULE` 资产无法进入合并引擎；即使已有 `rule_items`，开新版本后也会丢失 |
| 3 | **技术栈匹配字段错位** | `V2__assets.sql` 强约束 `scope='TECH_STACK'` 必须填写 `tech_stack` 字段，但 `RuleMergeService.collectTechStackRules()`（`RuleMergeService.java:109-115`）实际拿 `asset.getTags()` 去匹配 `project.getTechStacks()` | 按表单规范填了 `techStack` 但没重复填进 `tags` 的规则无法命中项目 |
| 4 | **治理与反馈链路空白** | `V4__projects_and_approvals.sql` 创建了 `audit_logs` 表，但无任何业务写入；项目仅能绑 `RULE` 不能绑 `SKILL`/配置；无版本 Diff、无效果示例、无失效上报；`About.vue:26-31` 仍残留已取消的“审阅”文案 | 缺少可信度背书、升级感知与企业审计追溯 |
| 5 | **本地生产体验割裂** | 研发在 TRAE 中写好 Skill/Rule 后，只能切到网页文本框手工粘贴正文并逐个上传附件 | 供给门槛高，平台容易沦为少数管理员维护的空壳 |

### 1.2 核心设计原则

1. **TRAE 一等公民，协议保持开放**：
   - 默认导出、CLI 同步、MCP 接入均优先对齐 TRAE 目录与配置规范：
     - 项目规则：`.trae/rules/*.md`（合并主文件 `.trae/rules/project_rules.md`，控制体积建议 ≤ 20 KB）
     - 项目技能：`.trae/skills/<slug>/SKILL.md`（带 YAML frontmatter，附件与 `SKILL.md` 同级平铺）
     - MCP 配置：`.trae/mcp.json`（支持远端 HTTP/SSE 与本地 `stdio` 两种模式）
   - 通过可插拔的 `TargetAdapter` 同时兼容 `claude`（`.claude/skills/` + `CLAUDE.md`）、`cursor`（`.cursor/rules/*.mdc`）和 `generic`（`AGENTS.md` + `.agents/skills/`）。
2. **最小运维增量**：
   - **MCP Server 直接内置在现有 Spring Boot 后端**（`/api/mcp`），不引入额外中间件或常驻微服务；同时在 CLI 中提供 `mcp-stdio` 本地桥接子命令，确保任何版本 TRAE（无论原生支持 HTTP/SSE 还是仅支持 `stdio`）都能零障碍接入。
3. **严格守住现有工程红线（Codex 执行守则）**：
   - **严禁修改已应用的 `V1`–`V9` Flyway 迁移脚本**，新表与字段统一从 `V10__` 开始递增。
   - 遵循 `V1__users_and_teams.sql` 既定 DDL 约定：主键 `UUID DEFAULT gen_random_uuid()`、时间 `TIMESTAMPTZ`、枚举用 `TEXT + CHECK`、不变量下沉到数据库约束/触发器。
   - 遵守 `V5__invariants.sql`：严禁尝试修改已发布版本（`PUBLISHED`/`DEPRECATED`/`WITHDRAWN`）的 `body`、`asset_files`、`rule_items`，所有修改必须作用在 `DRAFT` 版本上。
   - 遵守 `SessionAuthFilter.java` 注释约定：自定义 Servlet Filter **严禁加 `@Component`**，必须由 `SecurityConfig` 显式构造并在 `AnonymousAuthenticationFilter.class` 之前注册。
   - 所有新增后端功能必须配套 JUnit 5 + PostgreSQL 集成测试，保持既有后端 97 项测试与前端 27 项契约测试全绿。

---

## 2. 总体目标架构

```mermaid
flowchart LR
    subgraph DevEnv["研发本地环境（TRAE 为主）"]
        TRAE["TRAE IDE / Agent\n.trae/rules/*.md\n.trae/skills/*/SKILL.md\n.trae/mcp.json"]
        CLI["ai-asset CLI (Node/TS)\nadd / sync / status / publish / mcp-stdio"]
        LOCK["ai-assets.lock.json\n(slug + version + sha256)"]
        TRAE <-->|"读写 .trae/ 文件"| CLI
        CLI <--> LOCK
        TRAE <-->|"MCP (HTTP/SSE 或 stdio 桥接)"| CLI
    end

    subgraph Web["Web 浏览器"]
        Portal["公开门户 & 管理后台 (Vue 3)\nToken管理 / 规则可视化 / Diff / 反馈 / 安全报告"]
    end

    subgraph Backend["Spring Boot 3.3.5 后端（单实例零新增中间件）"]
        Auth["双轨鉴权层\nApiTokenAuthFilter (Bearer PAT)\n+ SessionAuthFilter (Cookie)"]
        MCP["内置 MCP Server\n/api/mcp (JSON-RPC 2.0 只读)"]
        Compiler["多端编译导出引擎\nTRAE / Claude / Cursor / Generic"]
        Merge["三层规则合并引擎\nOrg < TechStack < Project + 溯源"]
        Bundle["项目资产套件服务\nManifest + Bundle ZIP + 过期检测"]
        Scanner["发布前静态安全扫描\n密钥/危险命令/外联检测"]
        Audit["审计 & 多渠道统计\nWEB / CLI / MCP"]
    end

    subgraph Storage["持久化层"]
        PG[("PostgreSQL 16\nFlyway V1~V12")]
        NAS[("NAS / 本地文件存储\nFileStorage")]
    end

    TRAE -->|"MCP Streamable HTTP / SSE\n(Bearer PAT)"| Auth
    CLI -->|"REST API (Bearer PAT)"| Auth
    Portal -->|"REST API (Session Cookie)"| Auth

    Auth --> MCP
    Auth --> Compiler
    Auth --> Merge
    Auth --> Bundle
    Auth --> Scanner
    Auth --> Audit

    MCP --> PG
    Compiler --> PG
    Compiler --> NAS
    Merge --> PG
    Bundle --> PG
    Audit --> PG
```

---

## 3. 数据库设计（Flyway V10 ~ V12）

> 说明：以下迁移拆分为 3 个语义独立的脚本，便于 Codex 按 Milestone 逐步落地与回滚测试。

### 3.1 `V10__rule_items_and_project_bundles.sql`（规则治理修复 + 项目资产套件）

```sql
-- 1. 扩展资产类型：新增 MCP_CONFIG（团队共享 MCP Server 模板）
ALTER TABLE assets DROP CONSTRAINT IF EXISTS assets_type_check;
ALTER TABLE assets
  ADD CONSTRAINT assets_type_check
  CHECK (type IN ('RULE', 'SKILL', 'DOCUMENT', 'MCP_CONFIG'));

-- 2. 扩展资产元数据：适用工具、推荐模型、使用示例
ALTER TABLE assets
  ADD COLUMN IF NOT EXISTS compatible_tools TEXT[] NOT NULL DEFAULT '{trae}',
  ADD COLUMN IF NOT EXISTS recommended_models TEXT[] NOT NULL DEFAULT '{}',
  ADD COLUMN IF NOT EXISTS usage_example TEXT;

CREATE INDEX IF NOT EXISTS assets_compatible_tools_idx
  ON assets USING gin(compatible_tools);

-- 3. 项目资产套件绑定表（支持绑定 SKILL / DOCUMENT / MCP_CONFIG，与既有 project_rules 共存）
--    说明：保留 project_rules 表与既有 API 不破坏向后兼容；项目级 RULE 仍走 project_rules，
--    非 RULE 类资产（SKILL / DOCUMENT / MCP_CONFIG）走 project_assets。
CREATE TABLE project_assets (
  id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id       UUID        NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  asset_id         UUID        NOT NULL REFERENCES assets(id) ON DELETE RESTRICT,
  asset_version_id UUID        NOT NULL REFERENCES asset_versions(id) ON DELETE RESTRICT,
  enabled          BOOLEAN     NOT NULL DEFAULT true,
  added_by         UUID        NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX project_assets_uk ON project_assets(project_id, asset_id);
CREATE INDEX project_assets_version_idx ON project_assets(asset_version_id);

-- 复用 V5 不可变/已发布校验思路：项目只能绑定已发布或已弃用版本，且资产须为非 RULE 类型
CREATE OR REPLACE FUNCTION trg_project_asset_valid()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
  v_status TEXT;
  v_asset_id UUID;
  v_type TEXT;
BEGIN
  SELECT av.status, av.asset_id, a.type
    INTO v_status, v_asset_id, v_type
    FROM asset_versions av
    JOIN assets a ON a.id = av.asset_id
   WHERE av.id = NEW.asset_version_id;

  IF v_status IS NULL THEN
    RAISE EXCEPTION '资产版本不存在：%', NEW.asset_version_id
      USING ERRCODE = 'foreign_key_violation';
  END IF;
  IF v_asset_id <> NEW.asset_id THEN
    RAISE EXCEPTION 'asset_id 与 asset_version_id 不匹配'
      USING ERRCODE = 'integrity_constraint_violation';
  END IF;
  IF v_type = 'RULE' THEN
    RAISE EXCEPTION 'RULE 类型资产请使用 project_rules 表绑定'
      USING ERRCODE = 'integrity_constraint_violation';
  END IF;
  IF v_status NOT IN ('PUBLISHED', 'DEPRECATED') THEN
    RAISE EXCEPTION '项目只能选用已发布或已弃用的版本，当前为 %', v_status
      USING ERRCODE = 'integrity_constraint_violation';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER project_asset_valid
  BEFORE INSERT OR UPDATE ON project_assets
  FOR EACH ROW EXECUTE FUNCTION trg_project_asset_valid();
```

### 3.2 `V11__api_tokens_and_usage_channels.sql`（个人访问令牌 PAT + 多渠道取用统计）

```sql
-- 1. 个人访问令牌（Personal Access Token），供 TRAE MCP 与 CLI 认证
CREATE TABLE api_tokens (
  id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id      UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  name         TEXT        NOT NULL,
  -- 明文格式：aia_<32字节随机base64url>，数据库仅存前12位用于展示 + SHA-256 哈希
  token_prefix TEXT        NOT NULL,
  token_hash   TEXT        NOT NULL UNIQUE,
  -- 权限范围：assets:read, assets:publish, projects:read, mcp:read
  scopes       TEXT[]      NOT NULL DEFAULT '{assets:read,projects:read,mcp:read}',
  expires_at   TIMESTAMPTZ,
  last_used_at TIMESTAMPTZ,
  revoked_at   TIMESTAMPTZ,
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),

  CONSTRAINT api_tokens_hash_len CHECK (length(token_hash) = 64),
  CONSTRAINT api_tokens_scopes_nonempty CHECK (cardinality(scopes) > 0)
);

CREATE INDEX api_tokens_user_idx ON api_tokens(user_id, created_at DESC);
CREATE INDEX api_tokens_active_hash_idx ON api_tokens(token_hash) WHERE revoked_at IS NULL;

-- 2. 扩展资产下载/取用记录，区分渠道与目标工具
ALTER TABLE asset_downloads
  ADD COLUMN IF NOT EXISTS channel TEXT NOT NULL DEFAULT 'WEB'
    CHECK (channel IN ('WEB', 'CLI', 'MCP')),
  ADD COLUMN IF NOT EXISTS target_tool TEXT;

CREATE INDEX IF NOT EXISTS asset_downloads_channel_idx
  ON asset_downloads(channel, downloaded_at DESC);
```

### 3.3 `V12__asset_feedback_and_security_scans.sql`（反馈/失效上报 + 发布安全扫描记录）

```sql
-- 1. 资产反馈、有用评价与失效上报
CREATE TABLE asset_feedbacks (
  id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  asset_id         UUID        NOT NULL REFERENCES assets(id) ON DELETE CASCADE,
  asset_version_id UUID        REFERENCES asset_versions(id) ON DELETE SET NULL,
  user_id          UUID        NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
  kind             TEXT        NOT NULL CHECK (kind IN ('UPVOTE', 'COMMENT', 'OUTDATED_REPORT')),
  content          TEXT,
  status           TEXT        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'RESOLVED')),
  resolved_by      UUID        REFERENCES users(id) ON DELETE SET NULL,
  resolved_at      TIMESTAMPTZ,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),

  CONSTRAINT asset_feedbacks_content_check
    CHECK (kind = 'UPVOTE' OR (content IS NOT NULL AND length(trim(content)) > 0))
);

-- 每位用户对同一资产只能点一次“有用”
CREATE UNIQUE INDEX asset_feedbacks_upvote_uk
  ON asset_feedbacks(asset_id, user_id) WHERE kind = 'UPVOTE';
CREATE INDEX asset_feedbacks_asset_idx
  ON asset_feedbacks(asset_id, created_at DESC);
CREATE INDEX asset_feedbacks_open_reports_idx
  ON asset_feedbacks(asset_id) WHERE kind = 'OUTDATED_REPORT' AND status = 'OPEN';

-- 2. 发布前静态安全扫描记录
CREATE TABLE asset_security_scans (
  id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  asset_version_id UUID        NOT NULL REFERENCES asset_versions(id) ON DELETE CASCADE,
  result           TEXT        NOT NULL CHECK (result IN ('PASS', 'WARN', 'BLOCK')),
  -- findings JSON 数组：[{severity, ruleId, filePath, line, message}]
  findings         JSONB       NOT NULL DEFAULT '[]'::jsonb,
  scanned_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX asset_security_scans_version_idx
  ON asset_security_scans(asset_version_id, scanned_at DESC);
```

---

## 4. 模块详细设计

### 模块 A：三层规则治理闭环与项目资产套件（P0）

#### A.1 `rule_items` 录入、Markdown 自动解析与版本继承

1. **草稿规则条目 API**（新建 `RuleItemController.java`，路径挂载在 `/api/assets/{assetId}` 下）：
   - `GET /api/assets/{assetId}/rule-items?versionNo=`：返回指定版本（默认当前展示版本）的有序 `rule_items` 列表；鉴权与 `AssetController.detail` 一致。
   - `PUT /api/assets/{assetId}/draft/rule-items`：仅负责人或管理员、且仅在 `RULE` 资产存在 `DRAFT` 版本时可写；整体替换该草稿的 `rule_items`（事务内先删后插），校验：
     - `ruleKey` 符合 `^[a-z0-9]+(\.[a-z0-9-]+)+$` 且同草稿内不重复；
     - `title`、`body` 非空；
     - `level` ∈ `{REQUIRED, RECOMMENDED}`；
     - `pathGlobs` 自动 trim 去空项。
2. **Markdown 双向友好：约定语法自动解析（`RuleMarkdownParser.java`）**：
   - 为了不强迫作者离开 Markdown 去逐条填复杂表单，提供“从正文解析规则条目”能力（前端按钮“从 Markdown 解析规则” + API `POST /api/assets/{assetId}/draft/parse-rules`）：
   - 约定语法如下：
     ```markdown
     ## [java.spring.no-field-injection] 禁止字段注入
     <!-- level: REQUIRED; globs: src/main/java/**/*.java, !src/test/** -->
     所有 Spring Bean 依赖必须使用构造器注入，禁止在字段上使用 `@Autowired`。
     ```
   - 解析器提取 `ruleKey`、`title`、`level`（默认 `RECOMMENDED`）、`pathGlobs`、`body` 与顺序 `sortOrder`，返回预览结果并可一键写入草稿 `rule_items`；同时支持将结构化 `rule_items` 反向渲染为规范 Markdown。
3. **修复 `AssetService.newDraft()` 漏拷贝 `rule_items` 的 Bug**：
   - 在 `AssetService.java:170-181` 拷贝 `AssetFile` 之后，同步查询 `ruleItemRepository.findByAssetVersionIdOrderBySortOrder(latest.getId())` 并深拷贝到新草稿 `v.getId()`。
4. **更新 `content_hash` 计算覆盖 `rule_items`**：
   - 在 `AssetService.publish()`（`AssetService.java:139-143`）计算 SHA-256 时，除 `body` 和 `attachments` 外，追加排序后的 `rule_items`（`ruleKey`, `level`, `title`, `body`, `pathGlobs`），确保规则条目也受哈希保护。
   - 允许 `RULE` 资产在 `body` 为空但 `rule_items` 非空时正常发布。

#### A.2 修复 `RuleMergeService` 与覆盖溯源

1. **修复技术栈匹配逻辑（`RuleMergeService.java:95-130`）**：
   - 将项目 `techStacks` 转为小写集合 `projectTechSet`。
   - 对 `scope = TECH_STACK` 且未归档的 `RULE` 资产，优先匹配 `asset.getTechStack().toLowerCase()` 是否在 `projectTechSet` 中；为兼容旧数据，若 `techStack` 未命中且 `tags` 非空，可回退检查 `tags`（大小写不敏感）。
2. **增强合并结果溯源模型（`MergedRuleItemDto`）**：
   - 替换 `MergedRulesDto` 直接暴露 JPA 实体 `RuleItem` 的做法，返回专用 DTO，每条包含：
     - 规则本体：`ruleKey`, `title`, `body`, `level`, `pathGlobs`, `sortOrder`
     - 来源信息：`sourceScope` (`ORGANIZATION` | `TECH_STACK` | `PROJECT`), `sourceAssetId`, `sourceAssetSlug`, `sourceAssetName`, `sourceVersionNo`
     - 覆盖追踪：`overriddenScopes: List<String>`（例如 `["ORGANIZATION"]` 表示该项目级规则覆盖了组织级同 key 规则）
3. **合并顺序稳定性**：
   - 同层级内按 `asset.slug` + `rule.sortOrder` 排序，避免数据库返回顺序抖动导致合并结果非确定性。
   - 合并规则输出默认排序：`REQUIRED` 优先于 `RECOMMENDED`，同级别按 `ORGANIZATION -> TECH_STACK -> PROJECT` + `sortOrder`。

#### A.3 项目资产套件（Project Bundle）与过期检测

在 `ProjectController.java` 新增端点：
- `GET /api/projects/{id}/assets`：列出项目绑定的非 RULE 资产（含资产摘要、绑定版本号、最新已发布版本号、是否过期 `outdated: boolean`）。
- `POST /api/projects/{id}/assets`：绑定 `SKILL` / `DOCUMENT` / `MCP_CONFIG` 的已发布版本。
- `PUT /api/projects/{id}/assets/{assetId}/upgrade` & `PUT /api/projects/{id}/rules/{assetId}/upgrade`：一键升级该项目绑定的某项资产到最新已发布版本（或指定 `assetVersionId`）。
- `DELETE /api/projects/{id}/assets/{assetVersionId}`：解绑资产。
- `GET /api/projects/{id}/manifest`：返回项目完整机器可读清单（供 CLI `sync` / `check` 使用）：
  ```json
  {
    "projectId": "...",
    "projectSlug": "smart-metro-web",
    "techStacks": ["vue3", "typescript", "spring-boot"],
    "generatedAt": "2026-12-04T03:00:00Z",
    "mergedRulesHash": "sha256...",
    "mergedRulesCount": 18,
    "rules": [
      { "assetId": "...", "slug": "vue3-strict", "scope": "TECH_STACK", "versionNo": 2, "latestVersionNo": 3, "contentHash": "...", "outdated": true }
    ],
    "assets": [
      { "assetId": "...", "type": "SKILL", "slug": "api-doc-gen", "versionNo": 1, "latestVersionNo": 1, "contentHash": "...", "outdated": false }
    ]
  }
  ```

---

### 模块 B：个人访问令牌（PAT）与双轨安全认证（P0）

#### B.1 令牌生成与校验规范
- 明文格式：`aia_` + 32 字节 `SecureRandom` 的 URL-Safe Base64（无 padding，总长 47 字符）。
- 仅在 `POST /api/tokens` 创建响应中返回一次明文 `plainTextToken`，数据库仅存 `token_prefix`（前 12 字符）和 `token_hash`（Hex SHA-256）。
- 支持的 Scopes：
  - `assets:read`：读取已发布资产、下载/导出、读取附件
  - `projects:read`：读取用户有权限的项目、合并规则、Manifest、Bundle
  - `mcp:read`：访问 `/api/mcp` 只读工具
  - `assets:publish`：允许通过 CLI 创建草稿、上传附件、发布版本（要求用户角色为 `AUTHOR` 或 `ADMIN`，运行时做 **用户角色 ∩ Token Scope** 交集校验！）

#### B.2 `ApiTokenAuthFilter` 设计
- 位置：`com.company.aiasset.security.ApiTokenAuthFilter`（**不加 `@Component`**）。
- 注册位置：在 `SecurityConfig` 中注册于 `SessionAuthFilter` 之前（两者都在 `AnonymousAuthenticationFilter` 之前）。
- 逻辑：
  1. 检查 `Authorization` 请求头是否以 `Bearer aia_` 开头；若不是，直接放行交给 `SessionAuthFilter`。
  2. 计算 SHA-256 查 `api_tokens`，校验：存在、未吊销（`revoked_at IS NULL`）、未过期（`expires_at IS NULL || expires_at > now`）、关联 `User.status == ACTIVE`。
  3. 任一失败直接返回 `401 Unauthorized` JSON（不静默降级为匿名）。
  4. 校验通过则构建 `UsernamePasswordAuthenticationToken`，principal 为 `User`，authorities 包含 `ROLE_<USER_ROLE>` 与 `SCOPE_<scope>`，并将 `tokenId` 存入 `details`；异步或节流（每 5 分钟至多更新一次）刷新 `last_used_at` 避免写放大。
- 端点清单（`ApiTokenController.java`）：
  - `GET /api/tokens`：列出当前用户的全部 Token（脱敏，仅 prefix、scopes、过期时间、最后使用时间、状态）
  - `POST /api/tokens`：创建 Token（必须已登录；支持选有效期 30天/90天/365天/永不过期）
  - `DELETE /api/tokens/{id}`：吊销 Token（设 `revoked_at = now()`，本人或 `ADMIN` 可操作）

---

### 模块 C：TRAE 一等公民多端编译导出引擎（P0）

重构并扩展现有 `AssetExportController.java`，引入策略接口 `AssetExportCompiler`：

#### C.1 目标平台映射矩阵

| 资产 / 导出维度 | `target=trae`（默认，公司主力） | `target=claude` | `target=cursor` | `target=generic` |
|---|---|---|---|---|
| **单 `SKILL` 导出** | `.trae/skills/<slug>/SKILL.md` + 附件同级 | `.claude/skills/<slug>/SKILL.md` + 附件同级 | `.cursor/skills/<slug>/SKILL.md` + 附件同级 | `.agents/skills/<slug>/SKILL.md` + 附件同级 |
| **单 `RULE` 导出** | `.trae/rules/<slug>.md` + 附件在 `files/` | `CLAUDE.md` 片段 / `<slug>.md` | `.cursor/rules/<slug>.mdc`（含 `globs`/`alwaysApply`） | `AGENTS.md` 片段 / `<slug>.md` |
| **单 `MCP_CONFIG` 导出** | `.trae/mcp.json`（标准 `mcpServers` JSON） | `.mcp.json` | `.cursor/mcp.json` | `mcp.json` |
| **单 `DOCUMENT` 导出** | `docs/ai-assets/<slug>/README.md` + `files/` | 同左 | 同左 | 同左 |
| **项目整套 Bundle ZIP** | `.trae/rules/project_rules.md`<br>`.trae/skills/<slug>/...`<br>`.trae/mcp.json`（若绑定 MCP）<br>`ai-assets.lock.json` | `CLAUDE.md`<br>`.claude/skills/<slug>/...`<br>`ai-assets.lock.json` | `.cursor/rules/*.mdc`（按 `pathGlobs` 拆文件）<br>`.cursor/skills/<slug>/...`<br>`ai-assets.lock.json` | `AGENTS.md`<br>`.agents/skills/<slug>/...`<br>`ai-assets.lock.json` |

#### C.2 TRAE 专属编译细节（必须严格遵守）

1. **`.trae/rules/project_rules.md` 体积与上下文优化**：
   - TRAE 规则文件建议保持精炼（官方社区建议控制在 ~20,000 字节内，防止挤占上下文窗口）。
   - 编译输出结构：
     ```markdown
     <!-- Generated by AI Asset Platform | project: smart-metro-web | hash: 8f3a1c2d | target: trae -->
     <!-- 请勿直接手工长期修改，更新请回到平台发版后执行 ai-asset sync -->

     # 项目 AI 编码规则（smart-metro-web）

     ## 一、强制规则（REQUIRED）
     ### 1. 禁止字段注入 (`java.spring.no-field-injection`)
     - 来源：组织级 / Java 编码基线 v2
     - 适用路径：`src/main/java/**/*.java`（排除 `src/test/**`）
     <规则正文>

     ## 二、建议规则（RECOMMENDED）
     ...
     ```
   - 当合并后的 `project_rules.md` 超过 `18,000` 字节时：
     - 在响应头添加 `X-Asset-Warning: rules-size-exceeds-recommended-20kb`；
     - 在前端预览页与 CLI 终端输出黄色提醒，建议拆分或精简 `RECOMMENDED` 规则。
2. **`.trae/skills/<slug>/SKILL.md` 格式**：
   - 开头必须为合法 YAML frontmatter（复用并保留 `AssetExportController.frontmatter()` 的安全转义逻辑）：
     ```markdown
     ---
     name: api-doc-gen
     description: "根据 Spring Controller 自动生成团队标准 OpenAPI 与接口文档"
     ---
     <!-- 来自团队 AI 资产库 | slug: api-doc-gen | version: v2 | hash: a1b2c3d4e5f6 -->
     ```
   - 随附脚本/模板（如 `scripts/gen.py`、`templates/doc.md`）与 `SKILL.md` 放在同一目录 `.trae/skills/<slug>/` 下，保证正文里的相对路径引用直接生效。
3. **新增项目级 Bundle 导出端点**：
   - `GET /api/projects/{id}/bundle?target=trae`：流式返回 ZIP（`StreamingResponseBody`，先校验所有附件存在再写响应头，复用 NAS 断联保护机制），并在导出成功前/后记录对应渠道的下载统计。
   - 兼容既有接口：`GET /api/assets/{assetId}/export` 增加可选参数 `target`（默认保持现有行为或 `raw`，当传入 `target=trae` 时按 `.trae/...` 路径打包；**注意不要破坏现有后端测试对 `export` ZIP 根路径为 `SKILL.md` / `README.md` 的断言**，建议 `layout=flat`（默认，向后兼容）与 `layout=workspace&target=trae` 区分）。

---

### 模块 D：平台内置只读 MCP Server（零中间件，TRAE 直连）（P0）

#### D.1 协议与传输选型
- 在后端新增 `com.company.aiasset.mcp` 包，实现标准 **MCP（Model Context Protocol，JSON-RPC 2.0，协议版本 `2024-11-05` / `2025-03-26` 兼容）**。
- 传输支持：
  1. **Streamable HTTP（推荐）**：`POST /api/mcp`（单请求-响应 JSON-RPC 2.0，最稳定、无长连接断流问题、兼容内网 Nginx/负载均衡）。
  2. **兼容 SSE（可选）**：`GET /api/mcp/sse` + `POST /api/mcp/messages`，兼容旧版 TRAE SSE 配置。
  3. **CLI `stdio` 桥接（兜底保底）**：`ai-asset mcp-stdio`，在本地作为 TRAE 的 `stdio` MCP Server 运行，内部转发 JSON-RPC 请求到 `POST /api/mcp`。**这样无论公司内网 TRAE 是哪个版本，都能 100% 稳定接入。**
- 鉴权：必须携带具有 `mcp:read` Scope 的 PAT（`Authorization: Bearer aia_...`）；所有返回数据**严格限定为已发布、未归档资产，以及该 Token 对应用户有权访问的项目**，绝不泄露草稿。

#### D.2 暴露的 MCP Tools 清单（全部只读、幂等）

| Tool 名称 | 输入参数 (JSON Schema) | 返回内容 | 典型 TRAE 使用场景 |
|---|---|---|---|
| `search_assets` | `query?: string`, `type?: RULE\|SKILL\|DOCUMENT\|MCP_CONFIG`, `scope?: string`, `techStack?: string`, `limit?: number (1-20)` | 匹配资产列表（`slug`, `name`, `type`, `scope`, `techStack`, `summary`, `latestVersionNo`, `tags`） | 开发者问 TRAE：“我们团队有没有数据库迁移或接口报错处理的规范/技能？” |
| `get_asset` | `slug: string`, `versionNo?: number` | 资产元数据 + 完整 Markdown 正文 + 附件清单（`relativePath`, `sizeBytes`, `mimeType`）+ `contentHash` | TRAE 搜索命中后，自动加载具体 Skill SOP 或规范全文并按步骤执行 |
| `get_asset_file` | `slug: string`, `relativePath: string`, `versionNo?: number` | 指定文本附件内容（限制文本/源码 MIME 且 ≤ 512 KB；二进制文件返回下载提示） | TRAE 读取 Skill 附带的 `templates/*.md` 或 `scripts/*.py` |
| `get_project_rules` | `projectSlug: string` | 该项目三层合并后的完整规则 Markdown + 统计摘要 + 覆盖说明 | TRAE 实时拉取项目最新基线规则，无需本地先同步 |
| `list_project_assets` | `projectSlug: string` | 项目关联的 Rules / Skills / Docs / MCP 配置清单及版本状态 | 新人问 TRAE：“这个项目配了哪些团队 AI 资产？” |

#### D.3 TRAE 配置示例（前端提供一键复制）

在管理后台“个人令牌页”与公开门户“帮助中心”直接渲染带当前服务器地址的配置片段：

**方式一：TRAE 本地 `stdio` 桥接（推荐，全版本 TRAE 兼容）**
```json
{
  "mcpServers": {
    "company-ai-assets": {
      "command": "ai-asset",
      "args": ["mcp-stdio"],
      "env": {
        "AI_ASSET_URL": "http://your-internal-host:8080",
        "AI_ASSET_TOKEN": "aia_xxxxxxxxxxxxxxxxxxxx"
      }
    }
  }
}
```

**方式二：TRAE 远端 HTTP/SSE 直连**
```json
{
  "mcpServers": {
    "company-ai-assets": {
      "url": "http://your-internal-host:8080/api/mcp",
      "headers": {
        "Authorization": "Bearer aia_xxxxxxxxxxxxxxxxxxxx"
      }
    }
  }
}
```

#### D.4 MCP 调用统计与限流保护
- `get_asset` 和 `get_project_rules` 成功返回时，记录到 `asset_downloads`（`channel = 'MCP'`，`target_tool = 'trae'`，可通过请求头 `X-Client-Tool` 识别）。
- 单次 Tool 响应文本上限 200 KB，避免超大文档冲爆 TRAE 上下文。

---

### 模块 E：极简跨平台 CLI 工具（`cli/`）（P0）

在仓库根目录新增独立子工程 `cli/`（Node.js 20+ / TypeScript，仅使用 Node 20 内置 `fetch`、`crypto`、`fs/promises`，打包为单文件 ESM/CJS，内网可通过公司私服 npm 安装或直接分发单文件脚本）。

#### E.1 命令规格

| 命令 | 功能说明 | 关键行为与约束 |
|---|---|---|
| `ai-asset login --url <url> --token <pat>` | 保存服务端地址与 PAT 到 `~/.ai-asset/config.json`（权限 0600），并调用 `GET /api/auth/me` 验证有效性 | 同时支持环境变量 `AI_ASSET_URL` / `AI_ASSET_TOKEN`（CI 友好） |
| `ai-asset search <q> [--type ...] [--tech ...]` | 表格输出匹配的已发布资产（slug、类型、版本、简介） | 支持 `--json` 输出 |
| `ai-asset add <slug>[@vN] [--target trae]` | 安装单个资产到当前仓库对应目录（默认 `trae`），验证 `content_hash`，更新 `ai-assets.lock.json` | 写入前若检测到目标文件被本地手工修改（与 lock 哈希不符），提示冲突，需 `--force` 覆盖 |
| `ai-asset sync --project <project-slug> [--target trae]` | 读取项目 `/manifest`，一键同步合并后的 `.trae/rules/project_rules.md` + 所有绑定的 `.trae/skills/<slug>/` + `.trae/mcp.json` 片段，并更新 `ai-assets.lock.json` | 幂等操作；若 `contentHash` 未变则跳过下载；支持 `--dry-run` 预览变更 |
| `ai-asset status` / `ai-asset check [--strict]` | 比对本地 `ai-assets.lock.json` 与远端最新版本及本地文件漂移 | `--strict` 在存在“组织级 REQUIRED 规则落后”或“本地哈希篡改”时返回退出码 1，可直接接入 GitLab CI / pre-push |
| `ai-asset publish <path> [--slug ...] [--type SKILL\|RULE] [--changelog "..."] [--publish]` | **打通反向生产链路**：扫描本地 `.trae/skills/<slug>/` 目录（读 `SKILL.md` frontmatter 与正文 + 递归收集附件），自动匹配或创建草稿、上传附件、保存正文；带 `--publish` 时直接发布新版本 | 复用服务端全部安全上传校验；自动忽略 `.git`、`node_modules`、`__pycache__`、`.DS_Store` |
| `ai-asset mcp-stdio` | 监听 `stdin`/`stdout` 行分隔 JSON-RPC 2.0，转发到后端 `POST /api/mcp`，日志仅输出到 `stderr` | 严禁向 `stdout` 打印任何非 JSON-RPC 内容 |

#### E.2 `ai-assets.lock.json` 格式规范

```json
{
  "schemaVersion": 1,
  "server": "http://ai-asset.internal",
  "target": "trae",
  "projectSlug": "smart-metro-web",
  "syncedAt": "2026-12-04T03:15:00Z",
  "mergedRules": {
    "file": ".trae/rules/project_rules.md",
    "hash": "sha256-of-rendered-rules"
  },
  "assets": {
    "api-doc-gen": {
      "assetId": "uuid",
      "type": "SKILL",
      "versionNo": 2,
      "contentHash": "sha256-from-server",
      "installedPath": ".trae/skills/api-doc-gen"
    }
  }
}
```

---

### 模块 F：资产可信度、安全门禁与协作闭环（P1）

#### F.1 发布前静态安全扫描（`AssetSecurityScanner.java`）
在 `AssetService.publish()` 发布草稿前自动执行（同时提供草稿期预览接口 `POST /api/assets/{id}/draft/scan`）：
- **扫描范围**：草稿正文 `body`、`rule_items.body`、以及所有文本/源码类 `asset_files`（含 ZIP 内文本项）。
- **内置规则集（首期 3 类高价值检查）**：
  1. **硬编码敏感凭据（`BLOCK`）**：AWS Key (`AKIA...`)、私钥头 (`-----BEGIN (RSA|EC|OPENSSH) PRIVATE KEY-----`)、通用 Bearer/JWT/高置信度 `api_key=` / `password=` 赋值（排除明显占位符如 `YOUR_TOKEN`、`xxx`、`example`）。
  2. **高危破坏性命令（`BLOCK`）**：`rm -rf /`、管道直执行远程脚本 `curl ... | sh` / `wget ... | bash`、典型反弹 Shell 模式（`/dev/tcp/`）。
  3. **可疑外部地址 / Prompt 风险提示（`WARN`）**：包含公网 IP 或非白名单域名（可在配置中设置内网安全域名白名单），不阻断发布，但记录告警并在详情页提示。
- 扫描结果持久化至 `asset_security_scans`；若结果为 `BLOCK`，拒绝发布并返回 `422 Unprocessable Entity` 及结构化 `findings` 列表，方便前端高亮定位。

#### F.2 版本 Diff 与反馈闭环
- **版本 Diff**：
  - 后端接口 `GET /api/assets/{id}/diff?fromVersion=1&toVersion=2`：返回两版 `body`、附件变更列表（`ADDED` / `REMOVED` / `MODIFIED` 按 `relativePath` + `contentHash` 对比）、`rule_items` 变更列表（按 `ruleKey` 对比）。
  - 前端在公开详情页与管理详情页提供“版本对比”抽屉，渲染正文行级 Diff 与附件/规则变更卡片。
- **有用评价、评论与失效上报**：
  - 端点：`GET/POST /api/assets/{id}/feedbacks`、`POST /api/assets/{id}/upvote`（切换点赞）、`POST /api/assets/{id}/feedbacks/{feedbackId}/resolve`（作者或管理员标记已处理）。
  - 管理工作台首页新增“待处理的失效上报”提醒卡片，形成“使用 → 反馈 → 迭代发版”闭环。

#### F.3 审计日志与统计看板升级
- 新建 `AuditLog` 实体、`AuditLogRepository`、`AuditLogService`，在以下关键操作事务内追加写入 `audit_logs`：
  - `ASSET_CREATE` / `ASSET_PUBLISH` / `ASSET_ARCHIVE`
  - `PROJECT_RULE_BIND` / `PROJECT_ASSET_BIND` / `PROJECT_ASSET_UPGRADE`
  - `TOKEN_CREATE` / `TOKEN_REVOKE`
  - `STORAGE_CONFIG_UPDATE`
  - `SECURITY_SCAN_BLOCK`
- 升级 `StatisticsService` 与管理后台看板：
  - 区分统计取用渠道占比：**Web 下载 / CLI 同步 / TRAE MCP 实时调用**。
  - 新增**项目基线健康度指标**：已关联项目总数、存在版本滞后规则/技能的项目数。
  - 修复公开门户 `About.vue` 中已过期的“审阅”文案，替换为“沉淀 → 发布 → TRAE 直连/同步 → 反馈迭代”。

---

## 5. 前端改造清单（Vue 3 / TypeScript）

1. **个人访问令牌页（`/admin/tokens`）**：
   - 侧边栏（所有已登录用户可见）新增“访问令牌”入口。
   - 支持新建 Token（选择 scopes 与有效期）、一次性复制明文、查看最后使用时间、吊销。
   - 页面下方直接展示 **“30 秒接入 TRAE”引导区**：一键复制 `ai-asset login ...`、`ai-asset sync ...` 以及 `.trae/mcp.json` 配置 JSON。
2. **公开详情页（`AssetPublicDetail.vue`）改造**：
   - 将单一“下载资产”按钮升级为 **“接入 TRAE / 获取资产”操作组**：
     - 主动作：一键复制 `ai-asset add <slug>@vN` 命令（未登录也可复制，引导更快）；
     - 下拉/次动作：按目标工具下载（TRAE ZIP / Claude Code ZIP / Cursor `.mdc` / 通用 ZIP）；
     - 展示兼容工具标签（`TRAE`、`Claude Code` 等）、使用示例（Before/After）、版本对比按钮、有用点赞与“报告已失效”入口。
3. **规则资产编辑页（`AssetDetail.vue`）改造**：
   - 当资产类型为 `RULE` 时，新增“结构化规则条目”标签页：支持列表增删改排序（`ruleKey`, `title`, `level`, `pathGlobs`, `body`），并提供“从 Markdown 正文解析”按钮。
   - 发布前提供“安全扫描预览”反馈展示；若被 `BLOCK` 则展示具体文件与行号原因。
4. **项目详情页（`ProjectDetail.vue`）改造**：
   - 合并规则视图增加来源层级徽章（组织/技术栈/项目）及“覆盖了低层规则”提示，新增“导出为 TRAE `.trae/rules/project_rules.md`”与“导出整套 TRAE Bundle ZIP”按钮。
   - 新增“项目关联技能与配置”面板（管理 `project_assets`），过期项高亮“有新版 vN 可升级”并支持查看 Diff 一键升级。
   - 顶部增加“一键复制 TRAE 同步命令：`ai-asset sync --project <slug>`”。
5. **帮助中心（`Help.vue`）与关于页（`About.vue`）更新**：
   - 增加 TRAE 接入图文步骤（CLI 安装、Token 配置、MCP 接入）；移除已废弃的“审阅”描述。

---

## 6. 生产安全与企业集成路线（P2 预留）

1. **CSRF 分层策略（上线公网/正式内网前开启）**：
   - `SecurityConfig` 增加配置开关 `app.security.csrf-enabled`（默认 `false` 保持本地开发与既有测试兼容，生产环境 `application-prod.yml` 设为 `true`）。
   - 开启时使用 `CookieCsrfTokenRepository.withHttpOnlyFalse()`，并对 `/api/mcp/**` 以及携带 `Authorization: Bearer aia_...` 的无状态请求豁免 CSRF。
2. **企业 SSO / OIDC 对接接口预留**：
   - 在 `users` 表后续（`V13`）增加 `external_subject` 与 `auth_provider` 字段，接入 Spring Security `oauth2Client` / OIDC 对接公司统一认证或企微/钉钉，保留本地管理员账号作为断网应急兜底。

---

## 7. API 契约总览（新增与变更）

| 方法与路径 | 鉴权 | 说明 |
|---|---|---|
| `GET /api/assets/{id}/rule-items` | Session / PAT (`assets:read`) | 读取资产版本的结构化规则条目 |
| `PUT /api/assets/{id}/draft/rule-items` | Session / PAT (`assets:publish`) | 替换草稿的规则条目 |
| `POST /api/assets/{id}/draft/parse-rules` | Session / PAT (`assets:publish`) | 从草稿 Markdown 解析规则条目（`apply=true` 时写入） |
| `POST /api/assets/{id}/draft/scan` | Session / PAT (`assets:publish`) | 预览草稿安全扫描结果 |
| `GET /api/assets/{id}/diff?fromVersion=&toVersion=` | Public(已发布) / Auth | 获取两版本正文、附件、规则条目 Diff |
| `GET /api/assets/{id}/export?versionNo=&layout=&target=` | Session / PAT (`assets:read`) | 支持 `layout=flat`(默认兼容) 与 `layout=workspace&target=trae\|claude\|cursor\|generic` |
| `GET/POST/DELETE /api/projects/{id}/assets` | Session / PAT (`projects:read`) | 管理项目绑定的非 RULE 资产（`SKILL`/`DOCUMENT`/`MCP_CONFIG`） |
| `PUT /api/projects/{id}/rules/{assetId}/upgrade` | Session / Owner | 升级项目绑定的规则资产到新版 |
| `PUT /api/projects/{id}/assets/{assetId}/upgrade` | Session / Owner | 升级项目绑定的套件资产到新版 |
| `GET /api/projects/{id}/manifest` | Session / PAT (`projects:read`) | 获取项目资产清单 JSON（供 CLI `sync`/`check`） |
| `GET /api/projects/{id}/bundle?target=trae` | Session / PAT (`projects:read`) | 流式导出整套 `.trae/` 项目套件 ZIP |
| `GET/POST/DELETE /api/tokens` | Session (已登录用户) | 个人访问令牌管理 |
| `POST /api/mcp` | PAT (`mcp:read`) | 内置 MCP Server（JSON-RPC 2.0 Streamable HTTP） |
| `GET/POST /api/assets/{id}/feedbacks` & `/upvote` | Public读 / Auth写 | 资产评论、有用点赞、失效上报与处理 |

---

## 8. 给 Codex 的分阶段实施计划（Task Slices 与验收门禁）

> **给 Codex 的执行说明**：请严格按 Slice 1 → Slice 6 顺序串行推进。每完成一个 Slice，必须先跑通该 Slice 的后端 `mvn test`、前端 `npm run test:contract` / `vue-tsc --noEmit` / `npm run build`（或 CLI 测试），确认无回归后再进入下一 Slice。

### Slice 1：规则治理闭环 + 项目套件 + 审计落盘（后端 + V10）
- **范围**：
  1. 新增 `V10__rule_items_and_project_bundles.sql`。
  2. 实现 `RuleItemController`、`RuleMarkdownParser`，修复 `AssetService.newDraft()` 深拷贝 `rule_items`、`AssetService.publish()` 纳入 `rule_items` 哈希。
  3. 修复 `RuleMergeService.collectTechStackRules()` 优先匹配 `asset.getTechStack()`，升级 `MergedRulesDto` 携带来源与覆盖信息。
  4. 新增 `ProjectAsset` 实体/仓库及 `ProjectController` 下的 `/assets`、`/upgrade`、`/manifest` 端点。
  5. 新增 `AuditLog` 实体/服务并在核心写操作中落盘。
- **验收测试**：
  - 集成测试覆盖：Markdown 解析 → 写入草稿 → 发布 → 新草稿继承 `rule_items` → 不可变触发器保护 → 项目三层合并（验证 `techStack` 精确命中 & 项目规则覆盖组织规则溯源）→ 项目套件绑定与一键升级 → 审计日志只追加。

### Slice 2：PAT 双轨认证 + TRAE 多端编译导出（后端 + V11）
- **范围**：
  1. 新增 `V11__api_tokens_and_usage_channels.sql`。
  2. 实现 `ApiToken`、`ApiTokenService`、`ApiTokenController`、`ApiTokenAuthFilter`（不加 `@Component`，注册于 `SessionAuthFilter` 前）。
  3. 实现 `AssetExportCompiler` 与 4 个 Target Adapter（`trae`、`claude`、`cursor`、`generic`），扩展 `/api/assets/{id}/export`（保持默认 `layout=flat` 完全向后兼容）并新增 `/api/projects/{id}/bundle?target=trae`。
  4. 扩展 `AssetDownload` 记录 `channel` 与 `targetTool`。
- **验收测试**：
  - PAT 测试：创建（仅一次明文）、有效 Bearer 访问受保护端点、Scope 不足返回 403、吊销/过期/用户禁用立即 401、与 Session Cookie 互不干扰。
  - 导出测试：解压校验 `target=trae` 生成的 `.trae/rules/project_rules.md`、`.trae/skills/<slug>/SKILL.md`（合法 YAML frontmatter + 附件同级）、`ai-assets.lock.json`；校验超 18KB 告警头；校验 `cursor` `.mdc` 包含 `globs`。

### Slice 3：内置只读 MCP Server（后端）
- **范围**：
  1. 新增 `com.company.aiasset.mcp` 包（`McpController`、`McpDispatcher`、`McpToolRegistry`、`McpProtocolDtos`）。
  2. 实现标准 JSON-RPC 2.0 生命周期方法：`initialize`、`notifications/initialized`、`ping`、`tools/list`、`tools/call`。
  3. 实现 5 个只读 Tool：`search_assets`、`get_asset`、`get_asset_file`、`get_project_rules`、`list_project_assets`，并记录 `channel='MCP'` 取用日志。
- **验收测试**：
  - MockMvc / 集成测试完整走通 `initialize` → `tools/list` → 5 个 `tools/call`；验证无 Token 返回 401、缺少 `mcp:read` Scope 返回 403、草稿与归档资产绝不可被 MCP 查出、二进制附件与路径穿越被拒绝。

### Slice 4：跨平台 CLI 工具（`cli/`）
- **范围**：
  1. 初始化 `cli/`（TypeScript + Node 20 内置 API，零重依赖），配置 `package.json` `bin: { "ai-asset": "./dist/cli.js" }`。
  2. 实现命令：`login`、`search`、`add`、`sync`、`status`、`check`、`publish`、`mcp-stdio`。
  3. 实现 `ai-assets.lock.json` 读写与本地修改冲突保护。
- **验收测试**：
  - 针对真实本地后端（或测试服务）跑通端到端测试：`login` → `publish` 本地 Skill 目录 → `search` → 在空目录 `add` / `sync --project` → 校验 `.trae/rules/project_rules.md` 与 `.trae/skills/` 文件完整性 → `check --strict` 返回 0 → 手改本地文件后 `check --strict` 返回 1 → 通过子进程向 `ai-asset mcp-stdio` 写入 JSON-RPC 验证 `tools/list` 和 `tools/call` 正常响应。

### Slice 5：安全扫描、版本 Diff、评价反馈（后端 + V12）
- **范围**：
  1. 新增 `V12__asset_feedback_and_security_scans.sql`。
  2. 实现 `AssetSecurityScanner` 并接入 `AssetService.publish()` 与 `/draft/scan`。
  3. 实现 `AssetDiffService`（`/diff` 端点）与 `AssetFeedbackController`（评论/点赞/失效上报/解决）。
  4. 扩展 `StatisticsService` 返回渠道分布（WEB/CLI/MCP）与项目版本滞后统计。
- **验收测试**：
  - 验证含模拟私钥或 `curl | sh` 的草稿被 `BLOCK`（422），含公网 URL 返回 `WARN` 但允许发布；验证 Diff 准确识别正文/附件/规则条目变更；验证重复点赞幂等与失效上报解决流程。

### Slice 6：前端工作台与门户全面升级（`frontend/`）
- **范围**：
  1. 新增 `Tokens.vue`（`/admin/tokens`，含一键复制 TRAE MCP 配置与 CLI 命令）。
  2. 升级 `AssetDetail.vue`（结构化 `rule_items` 编辑 + Markdown 解析 + 安全扫描提示 + 兼容工具/示例元数据）。
  3. 升级 `ProjectDetail.vue`（来源层级与覆盖标识 + 项目套件绑定/升级 + TRAE Bundle 导出 + 一键复制 `sync` 命令）。
  4. 升级 `AssetPublicDetail.vue`（一键复制 `ai-asset add` + 多目标导出下拉 + 版本 Diff 抽屉 + 点赞与失效上报）。
  5. 升级 `Statistics.vue`（渠道统计与待处理失效上报）、`Help.vue`（TRAE 接入指南）、`About.vue`（清理过期“审阅”文案）。
- **验收测试**：
  - `npm run test:contract`、`vue-tsc --noEmit`、`npm run build` 全通；
  - Playwright 覆盖桌面（1440px）与移动端（390px）关键路径：生成 Token 并复制 TRAE 配置、编辑并解析规则条目、项目合并规则来源展示与套件升级、公开页复制 CLI 命令与版本 Diff，无控制台错误与横向溢出。
