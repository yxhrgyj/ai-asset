---
name: Java Spring Boot 后端研发规范
slug: tech-java-spring
description: Spring Boot 3 + Java 21 + PostgreSQL 项目的编码与架构约束：依赖注入、事务锁边界、数据查询与接口契约。
scope: TECH_STACK
techStack: spring-boot
tags: [java, spring-boot, backend, postgresql]
compatibleTools: [trae, claude-code, cursor]
---

## [backend.spring.constructor-injection] 强制使用构造器注入
<!-- level: REQUIRED; globs: src/main/java/**/*.java -->
所有 Spring `@Service`、`@RestController`、`@Component` 必须使用构造器注入依赖，禁止在字段上使用 `@Autowired`。自定义 Servlet `Filter` 若已在 `SecurityConfig` 中手动注册，严禁额外添加 `@Component` 导致重复执行。

## [backend.spring.tx-and-locking] 明确事务边界与并发防竞态
<!-- level: REQUIRED; globs: src/main/java/**/*.java -->
- 写操作在 Service 层统一标注 `@Transactional`，纯查询标注 `@Transactional(readOnly = true)`；
- 对存在并发状态跃迁的资源（如草稿发布、资产绑定、余额/配额扣减），必须在事务内先用 `SELECT ... FOR UPDATE` 锁定主实体；
- 批量更新多条共享资源时，按主键升序排序后再加锁，避免并发死锁。

## [backend.sql.parameterized-and-paged] 禁止拼接 SQL 与无上限全表查询
<!-- level: REQUIRED; globs: src/main/java/**/*.java -->
- 所有 JPQL / Native SQL / `JdbcTemplate` 查询必须使用命名或位置参数绑定，严禁字符串拼接用户输入；
- 列表查询端点必须提供分页参数并在服务端强制封顶 `size`（如上限 100），禁止无上限返回全量集合；
- 禁止在循环内发起数据库查询（N+1），优先使用批量 `IN` 查询或 `JOIN` 一次性取回。

## [backend.api.dto-isolation] Controller 严禁直接暴露 JPA 实体
<!-- level: RECOMMENDED; globs: src/main/java/**/*Controller.java -->
所有对外接口入参与出参统一使用专用 `record` / DTO，避免数据库表结构演进导致接口契约漂移或意外泄露敏感字段（如密码哈希、Token 哈希）。
