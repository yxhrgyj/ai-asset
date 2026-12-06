# 数科院 TRAE 驾驭工程与轻量 SDD 实战手册

## 1. 为什么做组织级驾驭工程 + 轻量 SDD？
个人使用 AI 已经能明显加快写代码速度，但如果没有组织级统一的规则、SOP 与验证回路，代码风格分裂、隐蔽缺陷与 Review 压力会被成倍放大。

我们通过两套互补方法把个人经验转化为组织复利：
- **轻量 SDD（Spec-Driven Development）**：中等以上变更先花 15 分钟对齐 1～2 页可执行规格（边界、契约、红线、验收标准），人工把关 Spec 而非在数千行 AI 生成代码里大海捞针；
- **驾驭工程（Harness Engineering）**：通过本 AI 资产平台，把组织红线（`RULE`）、标准执行流（`SKILL`）、受控上下文（`MCP`）与确定性脚本统一打包同步到每个项目的 `.trae/` 目录。

## 2. 需求分级标准（防止重型瀑布化）

| 变更级别 | 典型例子 | 推荐流程 |
|---|---|---|
| **L1 轻量变更** | 文案修改、样式微调、明确的单点小 Bug | 直接在 TRAE 修改 → 跑单测/构建 → 提交 |
| **L2 标准需求** | 新增 API、页面模块、状态机调整、跨文件改造 | `sdd-spec-writer`（1 页轻量 Spec）→ 确认 → `sdd-slice-implementer` → `sdd-verify-and-review` |
| **L3 架构/治理需求** | 数据库迁移、鉴权改造、核心公共组件、跨系统集成 | 完整多 Slice Spec（含回滚与兼容红线）→ 评审 → 逐 Slice 实施与回归验证 |

## 3. 新项目 / 新员工 3 分钟接入 TRAE 闭环
1. 在平台管理后台 `/admin/tokens` 创建个人访问令牌（勾选 `资产读取`、`项目读取`、`MCP 读取`）；
2. 在终端登录并一键装配项目 Harness：
   ```bash
   ai-asset login --url http://your-platform-host --token YOUR_PAT
   ai-asset sync --project <project-slug> --target trae
   ```
3. 打开 TRAE 即可自动生效：
   - `.trae/rules/project_rules.md`：组织级 < 技术栈级 < 项目级三层合并规则；
   - `.trae/skills/sdd-*/SKILL.md`：按需触发的标准 SDD 编写、实施与验收技能；
   - `.trae/mcp.json`：直连公司 AI 资产库实时检索最新规范与脚本模板。
4. 在提交代码或 CI 门禁中执行 `ai-asset check --strict`，确保团队没有落后于组织级强制规则。

## 4. 让资产库持续进化
每次线上排障或 Code Review 发现共性坑点后，**不要只在聊天群里口头提醒**：
- 提炼成 1 条 `rule_items` 或 1 个 `SKILL`，执行 `ai-asset publish ./my-skill --publish` 推送新版；
- 团队成员在项目详情页查看版本 Diff 并一键升级，真正实现“踩一次坑，全院免疫”。
