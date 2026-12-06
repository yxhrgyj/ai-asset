---
name: sdd-verify-and-review
description: 驾驭工程确定性验收技能：在提交代码或发起 PR 前，按 Spec 验收条目逐项自检、运行确定性静态检查脚本与全量测试，并输出带证据的审查报告。
tags: [sdd, harness, review, verification, trae]
compatibleTools: [trae, claude-code, cursor]
---

# 确定性验收与自审技能（Verify & Review）

## 驾驭工程核心原则
**能用脚本和测试证明的，绝不只靠大模型口头承诺。**

## 执行步骤

### 第 1 步：运行确定性本地自检脚本
在项目根目录执行随附脚本（Node.js 20+ 零依赖）：
```bash
node .trae/skills/sdd-verify-and-review/scripts/pre-commit-check.mjs
```
检查范围：
1. `git diff --check`（尾随空白与冲突标记）；
2. 变更文件中是否疑似混入真实凭据、未清理的调试打印（`console.log` / `System.out.println`）或超大二进制文件；
3. 是否意外改动了历史已应用的数据库迁移脚本。

### 第 2 步：运行全量构建与自动化测试
按项目技术栈执行对应验证，必须全部退出码为 0：
- 后端：`mvn test`（或 `mvn.cmd test`）
- 前端：`npm run test:contract` + `npm run build`（含 `vue-tsc`）
- AI 资产基线检查（如已接入平台）：`ai-asset check --strict`

### 第 3 步：对照 Spec 做结构化 Code Review
重点审查 4 类高危问题，禁止走过场：
1. **权限越权**：是否存在匿名/普通用户/只读 Token 越权读取草稿或执行写操作？
2. **数据一致性**：并发写操作是否加行锁？异常处理是否导致部分状态提交或审计日志被误回滚？
3. **向后兼容**：既有 API 路径、返回字段和前端契约是否零破坏？
4. **验收闭环**：Spec 中每一条验收标准是否都有对应的真实测试输出支撑？

### 第 4 步：输出标准验收报告
按「通过项 / 阻塞问题（含文件与行号）/ 实测命令与结果 / 可否合并结论」四段输出，无实测证据不得宣称通过。
