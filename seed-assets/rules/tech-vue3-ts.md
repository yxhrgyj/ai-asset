---
name: Vue 3 + TypeScript 前端研发规范
slug: tech-vue3-ts
description: Vue 3 Composition API 与严格 TypeScript 项目的质量与安全约束：类型安全、防 XSS、异步态闭环与响应契约。
scope: TECH_STACK
techStack: vue3
tags: [vue3, typescript, frontend]
compatibleTools: [trae, claude-code, cursor]
---

## [frontend.ts.no-any] 禁止在业务代码中使用 any
<!-- level: REQUIRED; globs: frontend/src/**/*.ts, frontend/src/**/*.vue -->
接口响应、组件 Props/Emits、表单状态必须定义明确的 TypeScript 类型接口；未知错误统一捕获为 `unknown` 并通过类型守卫提取可读消息，提交前必须通过 `vue-tsc --noEmit` 零报错检查。

## [frontend.security.no-raw-vhtml] 严禁直接用 v-html 渲染未清洗内容
<!-- level: REQUIRED; globs: frontend/src/**/*.vue -->
展示用户输入的规则正文、评论、反馈或简介时默认使用文本插值 `{{ ... }}`。仅当需要渲染 Markdown 时允许使用 `v-html`，且必须经过统一的 `DOMPurify` 清洗管线，禁止绕过公共渲染器直接拼接 HTML。

## [frontend.ux.complete-async-states] 页面异步请求必须闭环四态并防竞态
<!-- level: REQUIRED; globs: frontend/src/views/**/*.vue, frontend/src/components/**/*.vue -->
- 所有数据加载区域必须同时处理：加载态（Loading）、空态（Empty）、错误态（含一键重试按钮）与正常态；
- 写操作按钮在请求进行中必须禁用（`disabled`），防止重复提交；
- 路由切换或快速筛选触发的并发请求必须使用自增请求序号（requestId）丢弃过期响应，防止旧数据覆盖新结果。

## [frontend.api.centralized-client] API 调用统一收敛至 src/api 层
<!-- level: RECOMMENDED; globs: frontend/src/**/*.ts, frontend/src/**/*.vue -->
禁止在页面组件中散落硬编码 `/api/...` 路径和手工 `fetch` 拼装；所有请求收敛到 `frontend/src/api/` 模块并统一处理鉴权失效（401）与错误提示。
