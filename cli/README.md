# AI 资产 CLI

CLI 需要 Node.js 20 或更高版本。运行 `npm ci` 和 `npm run build` 后，可直接分发单文件 `dist/cli.js`，或运行 `npm pack` 生成带 `ai-asset` 命令的 npm 包。

```sh
ai-asset login --url https://ai-asset.example.internal --token "$AI_ASSET_TOKEN"
ai-asset search api --type SKILL --json
ai-asset add api-doc-gen@v2
ai-asset sync --project smart-metro-web --dry-run
ai-asset sync --project smart-metro-web
ai-asset status
ai-asset check --strict
ai-asset publish .trae/skills/api-doc-gen --changelog "更新接口模板" --publish
```

- 安装默认使用 TRAE。`--target` 支持 `trae`、`claude`、`cursor` 和 `generic`。
- 取用使用 `assets:read`，项目同步使用 `projects:read`，发布使用具有作者或管理员角色的 `assets:publish`。
- CLI 使用 `ai-assets.lock.json` 记录已安装的版本和文件哈希。`add` 和 `sync` 发现本地文件改动时提示冲突，确认覆盖后可传 `--force`。`check --strict` 在文件被改动或组织级强制规则落后时返回 1。
- `publish` 默认保存草稿，`--publish` 发布新版本。规则可使用 `--type RULE`，识别到约定的结构化标题时会同步规则条目。
- `AI_ASSET_URL` 和 `AI_ASSET_TOKEN` 优先于登录文件。默认文件位于用户目录的 `.ai-asset/config.json`，可用 `AI_ASSET_CONFIG` 指定另一份配置。UNIX 文件权限为 `0600`，Windows 继承用户目录的访问控制。
- 下载和解压各支持至多 512 MiB。ZIP 入口与附件路径按目标工具校验。

## TRAE stdio 接入

在 TRAE 的 MCP 配置中将命令设为 `ai-asset`，参数设为 `["mcp-stdio"]`。桥接可使用已有登录配置，或在 TRAE 的环境变量配置中提供平台地址及具有 `mcp:read` 的令牌。桥接只向标准输出写 JSON-RPC 消息。

## 验证

`npm test` 验证 CLI 构建、ZIP 读取和工作区冲突处理。`npm run test:e2e` 需要一套可写的独立测试服务，使用 `AI_ASSET_E2E_URL`、`AI_ASSET_E2E_USERNAME` 和 `AI_ASSET_E2E_PASSWORD` 提供测试管理员会话。端到端测试会在该服务创建资产和项目，验证真实上传、发布、安装、同步、漂移检查及 MCP 桥接。
