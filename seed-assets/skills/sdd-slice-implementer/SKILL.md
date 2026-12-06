---
name: sdd-slice-implementer
description: 严格按照已确认的 SDD Spec 分 Slice 推进编码：先写测试/契约再写实现，严守修改边界，禁止越界重构或跳过验证。
tags: [sdd, harness, tdd, implementation, trae]
compatibleTools: [trae, claude-code, cursor]
---

# 按规格分片实施技能（Slice Implementer）

## 核心原则
**一次只推进一个 Slice，测试先绿再进下一片，绝不跨 Slice 顺手“大改特改”。**

## 执行步骤

### 第 1 步：加载上下文与红线核对
1. 完整读取目标 Spec 文档，重点锁定当前要实施的 Slice 范围、允许修改路径、数据库约束与错误码约定。
2. 对照同目录 `templates/slice-checklist.md` 建立本次 Slice 的执行检查单。

### 第 2 步：先写验收测试 / 契约断言（TDD）
1. 针对当前 Slice 的**正常路径 + 权限越权 + 关键边界条件（400/403/404/409/422）**先编写集成测试或契约测试。
2. 运行测试确认新用例按预期失败（或编译缺失目标符号），确保测试不是永远为真的空断言。

### 第 3 步：最小化高质量实现
1. 仅在 Spec 允许的模块内编写代码，复用项目既有工具类、异常处理和 DTO 风格。
2. 遇到 Spec 未覆盖的边缘情况时：
   - 属于防御性校验（如空值、并发锁、路径穿越防护）直接补齐并写入测试；
   - 属于业务语义变更或接口破坏性改动，**立即暂停并向研发确认**，严禁私自改契约。

### 第 4 步：闭环验证并汇报
1. 运行当前 Slice 对应模块测试 + 全量既有回归测试，确保 0 失败、0 跳过、0 类型报错。
2. 运行 `git diff --stat` 与 `git diff --check` 确认无范围外改动、无空白/编码问题。
3. 按 `templates/slice-checklist.md` 格式输出本 Slice 改动清单、测试证据与遗留风险，再进入下一 Slice。
