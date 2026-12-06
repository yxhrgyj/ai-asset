# AI 资产管理平台视觉与交互高级化升级方案（Precision AI Registry Redesign）

- **文档日期**：2026-12-04
- **目标**：在保留**数科院 / 青岛地铁品牌绿基因**和现有 100% 业务功能契约的前提下，将门户与后台从“传统政务/基础管理界面”升级为 **Linear / Vercel / Supabase 级别的精密 AI 研发资产平台视觉质感**。
- **执行方式**：本文档可直接作为设计规格书交给 Codex 分 3 个独立 Slice 落地，严禁破坏任何既有 `data-*`/路由/API 契约与 28 项前端契约测试。

---

## 1. 现状视觉诊断（为什么目前显得“普通”）

1. **色彩割裂、像两套皮肤硬拼**：
   - `portal.css` 主色为深绿 `#086b50`，但主按钮 Hover 却突然跳成高饱和亮蓝 `#043ebc`（`portal.css:31, 64`），焦点框为 `#165dff`，卡片 Hover 边框为浅蓝 `#9db8ed`；
   - 新增的 `trae.css` 仅 20 行基础骨架样式，导致 Token 页、规则条目编辑器、项目套件、版本 Diff 抽屉、反馈面板全部呈现“白底粗灰框 + 原生表单控件”的毛坯质感，与门户割裂。
2. **空间比例与层级平淡**：
   - 门户容器宽达 `min(1840px, 90%)`，在大屏下双列卡片被拉得过宽、信息松散；
   - 首页 Hero 为纯平实心深绿矩形，缺少空间景深、微光质感与“开发者一眼就能看懂的 AI 资产分发体验”。
3. **缺少开发者工具的“精密感”**：
   - 代码块、CLI 命令、`slug`、版本号、SHA-256 哈希混用常规正文样式，没有使用等宽字体（Monospace）+ 深色终端卡片（Slate-900）制造专业对比度。

---

## 2. 升级后的统一视觉语言（Design Tokens）

### 2.1 提纯后的色彩系统（深邃翡翠 × 冷灰精密画布 × 暗夜终端）
彻底移除与品牌绿冲突的 `#043ebc` 亮蓝 Hover，建立单主色 + 精致中性灰体系（全部满足 WCAG AA ≥ 4.5:1）：

```css
:root {
  /* 品牌翡翠绿（保留数科院基因，更具高级冷调质感） */
  --brand-950: #022c22;   /* Hero/深色侧栏底层 */
  --brand-900: #064e3b;   /* 主深绿 / 强交互态 */
  --brand-700: #047857;   /* 主按钮 Hover */
  --brand-600: #059669;   /* 主交互绿 / 选中态 */
  --brand-500: #10b981;   /* 品牌高光 / 暗底强调 */
  --brand-100: #d1fae5;   /* 浅绿徽章底 */
  --brand-50:  #ecfdf5;   /* 极浅绿悬停底 */

  /* 温润冷灰画布（取代纯白死板平铺） */
  --surface-canvas: #f8fafc;
  --surface-card:   #ffffff;
  --surface-subtle: #f1f5f9;
  --border-subtle:  #e2e8f0;
  --border-strong:  #cbd5e1;

  /* 文本层级 */
  --ink-primary:   #0f172a;
  --ink-secondary: #475569;
  --ink-muted:     #64748b;

  /* 深色终端与代码面板（立刻拉升 AI 研发平台高级感） */
  --terminal-bg:     #0b1220;
  --terminal-border: #1e293b;
  --terminal-text:   #e2e8f0;
  --terminal-accent: #34d399;

  /* 精密阴影与圆角 */
  --radius-sm: 6px;
  --radius-md: 10px;
  --radius-lg: 14px;
  --shadow-card: 0 1px 2px rgba(15, 23, 42, 0.04), 0 1px 1px rgba(15, 23, 42, 0.02);
  --shadow-card-hover: 0 10px 28px -8px rgba(6, 78, 59, 0.14), 0 2px 6px rgba(15, 23, 42, 0.04);
  --shadow-drawer: -12px 0 40px rgba(15, 23, 42, 0.18);

  /* 字体栈 */
  --font-sans: 'Inter', 'PingFang SC', 'Microsoft YaHei', system-ui, sans-serif;
  --font-mono: 'JetBrains Mono', 'Cascadia Code', 'Fira Code', ui-monospace, monospace;
}
```

### 2.2 资产类型专属精致微胶囊色板
- `RULE`（编码规则）：翡翠绿底 `#ecfdf5` / 字 `#065f46` / 边框 `#a7f3d0`
- `SKILL`（技能包）：青碧底 `#f0fdfa` / 字 `#115e59` / 边框 `#99f6e4`
- `MCP_CONFIG`（MCP 配置）：靛紫底 `#f5f3ff` / 字 `#5b21b6` / 边框 `#ddd6fe`
- `DOCUMENT`（规范文档）：琥珀底 `#fffbeb` / 字 `#92400e` / 边框 `#fde68a`

---

## 3. 核心页面高级感升级蓝图

### 3.1 公开门户首页（`PortalHome.vue` + `PortalLayout.vue`）
1. **通透毛玻璃顶栏（Sticky Glass Header）**：
   - `background: rgba(255, 255, 255, 0.84); backdrop-filter: blur(12px);`
   - 容器最大宽度从 `1840px` 收束至 **`min(1320px, 92%)`**，视觉立刻紧凑精致。
2. **科技感深邃 Hero 区（取代纯平绿块）**：
   - 背景采用深林绿径向渐变（`linear-gradient(135deg, #022c22 0%, #064e3b 52%, #0a5c46 100%)`）叠加极淡点阵工程网格（`radial-gradient(rgba(255,255,255,0.09) 1px, transparent 1px)`，`background-size: 22px 22px`）与右上角柔光光晕。
   - **左栏**：顶部新增极简状态胶囊 `TRAE · MCP · SDD 驾驭工程底座`，主标题更紧凑有张力，下方悬浮白色高对比搜索框（内嵌快捷键提示徽章）+ 毛玻璃分类切换胶囊（全部 / 规则 / 技能 / MCP 配置 / 文档）。
   - **右栏（亮点升级）**：替换静态插画为精致的 **暗夜终端模拟预览卡**（macOS 风格三圆点 + 等宽代码），直观展示：
     ```bash
     $ ai-asset sync --project smart-metro --target trae
     ✓ .trae/rules/project_rules.md   (12 rules merged)
     ✓ .trae/skills/sdd-spec-writer/  (v1 verified)
     ✓ .trae/mcp.json                 (company-ai-assets)
     ```
     下方带一个一键复制提示，3 秒让所有访客看懂这是企业级 AI 研发分发中心而非普通文档库。
3. **精密资产卡片（`PortalAssetCard.vue`）**：
   - 卡片改为纯白浮于 `#f8fafc` 浅灰画布上，1px 极细边框 + 悬停轻微上浮 `translateY(-2px)` + 品牌绿微阴影；
   - 图标缩小至精致的 `44px × 44px` 圆角方块（去掉臃肿的 68px 大色块），右上角放类型微胶囊，底部统一用等宽字体显示 `v1 · 取用 N 次 · 更新日期` 与技术栈标签。

### 3.2 资产详情页（`AssetPublicDetail.vue`）
1. **顶部操作区升级为“命令条 + 分层动作”**：
   - 在详情页标题下方增加一行精致的 **深色终端命令条**：`ai-asset add <slug>@vN --target trae` + 右侧一键复制按钮（复制成功后图标平滑切为绿勾 `已复制`）；
   - 次级按钮组（导出目标选择器 + 下载 ZIP + 版本对比）采用紧凑分段按钮样式，对齐精致。
2. **Markdown 阅读排版升级**：
   - 代码块统一升级为深色终端风格（`#0b1220` 背景 + 圆角 + 精致内边距），表格采用现代细横线无竖线排版，右侧边栏采用粘性定位（`position: sticky; top: 96px`）。

### 3.3 全面精装 `trae.css` 与 6 大治理组件
彻底重写 20 行毛坯 `trae.css`，让所有新功能模块具备统一的“高级工具感”：
1. **个人访问令牌页（`Tokens.vue`）**：
   - “接入 TRAE”区域升级为 **3-Tab 深色终端引导卡**（`TRAE MCP 配置` / `CLI 登录` / `项目一键同步`），切换清晰、右上角浮动复制按钮，告别三段白底灰块堆砌；
   - Token 列表每行采用卡片式排版，前缀用等宽徽章，状态用带圆点的药丸标签（有效绿点 / 过期琥珀 / 吊销灰）。
2. **版本对比抽屉（`AssetDiffDrawer.vue`）**：
   - 顶部固定栏（标题 + 起始/目标版本选择器 + 统计摘要 `+N / -M` + 关闭按钮）；
   - 正文 Diff 区升级为 **带行号列 + 等宽字体 + 柔和红绿高亮** 的 GitHub 风格代码视图；附件与规则变化升级为带 `新增/修改/删除` 语义色徽章的紧凑列表。
3. **安全扫描结果（`SecurityFindings.vue`）**：
   - 升级为带 4px 左侧语义色条的诊断卡片：`PASS` 极简绿条、`WARN` 琥珀预警卡、`BLOCK` 绯红阻断卡，每条 Finding 清晰展示 `规则 ID`、`文件路径:行号`（等宽）与修复建议。
4. **项目详情页（`ProjectDetail.vue` + `ProjectAssetSuite.vue`）**：
   - 合并规则卡片顶部增加清晰的层级路径徽章（组织级 / 技术栈级 / 项目级），被覆盖提示用精致琥珀胶囊展示；
   - 过期套件资产高亮“可升级”动态脉冲点，直接并排展示 `查看 Diff` 与 `一键升级`。
5. **后台工作台与侧边栏（`AdminLayout.vue` + `Statistics.vue`）**：
   - 侧边栏升级为深邃翡翠渐变（`#022c22 → #064e3b`）+ 选中态左亮绿指示条 + 微磨砂高亮；
   - 工作台治理概览新增 **取用渠道比例条（WEB / CLI / MCP 三色横向进度条）**，让管理者一眼看清 TRAE MCP 与 CLI 的组织渗透率。

---

## 4. 给 Codex 的分步实施约束（安全无回归）

如果决定让 Codex 实施本视觉升级方案，按以下 3 步执行并验收：
1. **UI Slice 1（全局 Design Tokens + 彻底精装 `trae.css` + 门户首页/顶栏/卡片重设计）**
2. **UI Slice 2（公开详情页深色命令条 + `Tokens.vue` 3-Tab 终端卡 + `AssetDiffDrawer` 代码行号视图 + `SecurityFindings` 诊断卡）**
3. **UI Slice 3（管理后台 `AdminLayout` 深色精装侧栏 + `Statistics.vue` 渠道比例条 + `ProjectDetail` / `RuleItemsEditor` 表单精装）**

### 必须守住的验收红线
- 不改任何后端 Java 代码与 API 路径；
- 保持 `frontend/test/*.test.mjs` **全部 28 项契约测试 100% 通过**、`vue-tsc -b && vite build` 零报错；
- 必须用 Playwright 覆盖 `1440px`（桌面）与 `390px`（手机）无横向溢出、无文字重叠、AA 对比度达标，并保留前后对比截图。
