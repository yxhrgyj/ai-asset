---
name: 组织级工程与安全基线规则
slug: org-engineering-baseline
description: 全院所有研发项目默认生效的强制工程红线：数据安全、架构不变量、错误处理与 AI 协作边界。
scope: ORGANIZATION
tags: [baseline, security, harness, sdd]
compatibleTools: [trae, claude-code, cursor, generic]
---

## [org.security.no-hardcoded-secrets] 严禁硬编码密钥与敏感凭据
<!-- level: REQUIRED -->
严禁在源码、配置文件、测试夹具或 Markdown 文档中硬编码真实密码、API Key、私钥、JWT 或访问令牌。
- 所有运行期凭据必须通过环境变量或受控密钥管理读取；
- 示例文档与配置模板中统一使用 `${ENV_VAR_NAME}` 或明确占位符（如 `YOUR_PAT`）。

## [org.db.immutable-migrations] 禁止修改已应用的数据库迁移脚本
<!-- level: REQUIRED; globs: **/db/migration/**, **/migrations/** -->
凡已合并主干或已在任意环境执行过的 Flyway / SQL 迁移脚本严禁回头修改。
- 任何表结构或约束调整必须新增递增版本号的迁移脚本；
- 核心业务不变量（唯一性、状态约束、防篡改）优先下沉到数据库 `CHECK` / `UNIQUE` / 触发器，不能只依赖应用层自觉。

## [org.error.explicit-boundary] 禁止静默吞错与泄露内部堆栈
<!-- level: REQUIRED -->
- 禁止空 `catch` 块或仅打印日志却返回成功的“静默降级”；
- 对外 API 错误必须返回结构化错误码与可读中文提示，禁止将数据库表结构、SQL 语句或完整异常堆栈直接暴露给客户端；
- 涉及外部存储（NAS/对象存储/第三方接口）失联时必须显式报错，禁止静默切回兜底目录造成数据分裂。

## [org.ai.verify-before-done] AI 改动交付前必须通过确定性验证
<!-- level: REQUIRED -->
使用 TRAE 或任意 AI 工具完成代码修改后，禁止仅凭“目视阅读代码”宣称完成。
- 必须实际运行与本次改动相关的单元测试、契约测试或编译检查；
- 新增核心逻辑或修复 Bug 必须补充对应的自动化回归用例，证明改动前失败、改动后通过。

## [org.git.minimal-diff] 保持变更聚焦与最小 Diff
<!-- level: RECOMMENDED -->
单次提交或 PR 只解决一个明确目标，避免顺手格式化无关文件或做范围外重构。涉及跨模块接口、表结构或核心状态流转的中等以上需求，先写 1～2 页轻量 Spec 对齐边界再编码。
