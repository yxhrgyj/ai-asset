import { isDeepStrictEqual } from 'node:util';
import { type Api, type Asset, type Detail, type Manifest, type MergedRule,
  type RuleItem, type Target } from './api.js';
import { readArchive } from './archive.js';
import { lockName, newLock, readLockJson, sha256, Workspace, type Lock, type LockState,
  type LockedAsset, type LockedRules } from './workspace.js';

const skillRoots: Record<Target, string> = {
  trae: '.trae/skills/', claude: '.claude/skills/', cursor: '.cursor/skills/', generic: '.agents/skills/',
};
const mcpFiles: Record<Target, string> = {
  trae: '.trae/mcp.json', claude: '.mcp.json', cursor: '.cursor/mcp.json', generic: 'mcp.json',
};

interface Layout { entry: string; installedPath: string; attachmentPrefix: string }

function layout(asset: Pick<Asset, 'type' | 'slug'>, target: Target): Layout {
  const doc = 'docs/ai-assets/' + asset.slug + '/';
  if (asset.type === 'SKILL') {
    const root = skillRoots[target] + asset.slug + '/';
    return { entry: root + 'SKILL.md', installedPath: root, attachmentPrefix: root };
  }
  if (asset.type === 'DOCUMENT') return { entry: doc + 'README.md', installedPath: doc, attachmentPrefix: doc + 'files/' };
  if (asset.type === 'MCP_CONFIG') {
    return { entry: mcpFiles[target], installedPath: mcpFiles[target], attachmentPrefix: doc + 'files/' };
  }
  const entry = target === 'trae' ? '.trae/rules/' + asset.slug + '.md'
    : target === 'cursor' ? '.cursor/rules/' + asset.slug + '.mdc'
    : target === 'claude' ? 'CLAUDE.md' : 'AGENTS.md';
  return { entry, installedPath: entry, attachmentPrefix: entry.slice(0, entry.lastIndexOf('/') + 1) + 'files/' };
}

function lockedHash(detail: Detail, rules: RuleItem[]): string {
  const components = [detail.body ?? ''];
  for (const file of detail.files) components.push(file.relativePath, file.contentHash);
  const previous = sha256(components.join('\0'));
  if (!rules.length || previous === detail.currentVersion?.contentHash) return previous;
  components.push('rule_items', String(rules.length));
  for (const rule of rules) {
    components.push(rule.ruleKey, rule.level, rule.title, rule.body, String(rule.sortOrder),
      String(rule.pathGlobs.length), ...rule.pathGlobs);
  }
  return sha256(components.join('\0'));
}

function renderedRules(items: RuleItem[]): string {
  return items.map(rule => {
    const globs = rule.pathGlobs.length ? '; globs: ' + rule.pathGlobs.join(', ') : '';
    return '## [' + rule.ruleKey + '] ' + rule.title + '\n<!-- level: ' + rule.level + globs + ' -->\n' + rule.body + '\n';
  }).join('\n');
}

function verifyAssetFiles(files: Map<string, Buffer>, paths: Layout, detail: Detail, rules: RuleItem[]): void {
  const primary = files.get(paths.entry);
  if (!primary) throw new Error('导出缺少资产入口 · ' + paths.entry);
  const expected = new Set([paths.entry]);
  for (const attachment of detail.files) {
    const name = paths.attachmentPrefix + attachment.relativePath;
    const bytes = files.get(name);
    if (!bytes || sha256(bytes) !== attachment.contentHash || bytes.length !== attachment.sizeBytes) {
      throw new Error('附件内容哈希不匹配 · ' + name);
    }
    expected.add(name);
  }
  if (files.size !== expected.size) throw new Error('导出包含资产清单之外的文件。');
  if (detail.asset.type === 'MCP_CONFIG') {
    if (!isDeepStrictEqual(JSON.parse(primary.toString('utf8')), JSON.parse(detail.body ?? ''))) {
      throw new Error('导出的 MCP 配置与发布内容不一致。');
    }
  } else {
    const published = Buffer.from(rules.length ? renderedRules(rules) : detail.body ?? '', 'utf8');
    if (!primary.subarray(primary.length - published.length).equals(published)) {
      throw new Error('导出正文与发布内容不一致。');
    }
  }
}

function startingLock(state: LockState, api: Api, target: Target, force: boolean): Lock {
  if (!state.lock) return newLock(api.url, target);
  if (state.lock.server === api.url && state.lock.target === target) return state.lock;
  if (!force) throw new Error('工作区锁定了其他平台地址或目标工具，确认切换后使用 --force。');
  return newLock(api.url, target);
}

function fileHashes(previous: Lock, obsolete: Iterable<string>, incoming: Map<string, Buffer>): Record<string, string> {
  const entries = new Map(Object.entries(previous.files ?? {}));
  for (const path of obsolete) entries.delete(path);
  for (const [path, content] of incoming) entries.set(path, sha256(content));
  return Object.fromEntries(entries);
}

export async function addAsset(api: Api, workspace: Workspace, reference: string, target: Target, force: boolean): Promise<void> {
  const match = /^([a-z0-9][a-z0-9-]{0,79})(?:@v([1-9]\d*))?$/.exec(reference);
  if (!match?.[1]) throw new Error('资产标识格式应为 slug 或 slug@vN。');
  const found = await api.findAsset(match[1], true);
  const versionNo = match[2] ? Number(match[2]) : found?.latest;
  if (!found || !versionNo || !Number.isSafeInteger(versionNo) || versionNo > 2_147_483_647) {
    throw new Error('资产没有可读取的已发布版本 · ' + reference);
  }
  const path = '/api/assets/' + found.asset.id;
  const detail = await api.json<Detail>(path + '?versionNo=' + versionNo);
  const published = detail.currentVersion;
  if (!published || published.status !== 'PUBLISHED' || published.versionNo !== versionNo) {
    throw new Error('指定版本不可取用 · ' + reference);
  }
  const rules = detail.asset.type === 'RULE' ? await api.json<RuleItem[]>(path + '/rule-items?versionNo=' + versionNo) : [];
  if (!published.contentHash || lockedHash(detail, rules) !== published.contentHash) {
    throw new Error('发布版本的 contentHash 校验失败 · ' + reference);
  }

  const state = await workspace.load();
  const previous = startingLock(state, api, target, force);
  const old = previous.assets[match[1]];
  if (old?.contentHash === published.contentHash && old.versionNo === versionNo && old.paths?.length &&
      !(await workspace.drift(previous, old.paths)).length) {
    console.log('已安装 · ' + detail.asset.slug + '@v' + versionNo);
    return;
  }
  const archive = await readArchive(await api.request(path + '/export?' + new URLSearchParams({
    versionNo: String(versionNo), layout: 'workspace', target,
  })));
  const paths = layout(detail.asset, target);
  verifyAssetFiles(archive, paths, detail, rules);
  for (const [slug, asset] of Object.entries(previous.assets)) {
    if (slug !== detail.asset.slug && asset.paths?.some(name => archive.has(name))) {
      throw new Error('导出与已安装资产共享路径 · ' + slug + '，可通过项目 Bundle 合并。');
    }
  }
  const obsolete = new Set(previous === state.lock ? old?.paths ?? [] : Object.keys(state.lock?.files ?? {}));
  for (const name of archive.keys()) obsolete.delete(name);
  const asset: LockedAsset = { assetId: detail.asset.id, type: detail.asset.type, versionNo,
    contentHash: published.contentHash, installedPath: paths.installedPath, paths: [...archive.keys()] };
  const next: Lock = { ...previous, syncedAt: new Date().toISOString(), assets: { ...previous.assets, [detail.asset.slug]: asset },
    files: fileHashes(previous, obsolete, archive) };
  await workspace.install(state, next, archive, obsolete, force);
  console.log('已安装 · ' + detail.asset.slug + '@v' + versionNo + ' → ' + paths.installedPath);
}

function assetMatches(old: LockedAsset | undefined, current: Manifest['assets'][number]): boolean {
  return old?.assetId === current.assetId && old.versionNo === current.versionNo && old.contentHash === current.contentHash;
}

async function organizationHash(api: Api, projectRoute: string): Promise<string> {
  const merged = await api.json<{ rules: MergedRule[] }>(projectRoute + '/merged-rules');
  const required = merged.rules.filter(rule => rule.sourceScope === 'ORGANIZATION' && rule.level === 'REQUIRED')
    .sort((left, right) => left.ruleKey < right.ruleKey ? -1 : left.ruleKey === right.ruleKey ? 0 : 1)
    .map(rule => [rule.ruleKey, rule.sourceAssetId, rule.sourceVersionNo, rule.title, rule.body, rule.pathGlobs]);
  return sha256(JSON.stringify(required));
}

function verifyLockedRules(locked: LockedRules | undefined, archive: Map<string, Buffer>, manifest: Manifest,
                           target: Target): string[] {
  if (!locked) throw new Error('Bundle 缺少合并规则记录。');
  // 路径都是平台生成的 ASCII 字符，按 Java String 的顺序复核多文件总哈希。
  const hashed = Object.entries(locked.files ?? {}).sort(([left], [right]) => left < right ? -1 : left === right ? 0 : 1);
  for (const [path, hash] of hashed) {
    const bytes = archive.get(path);
    if (!bytes || sha256(bytes) !== hash) throw new Error('Bundle 合并规则哈希不匹配 · ' + path);
  }
  if (hashed.length || !locked.file) {
    if (target !== 'cursor' || locked.hash !== sha256(hashed.map(([p, h]) => p + '\0' + h).join('\0'))) {
      throw new Error('Bundle 合并规则总哈希不匹配。');
    }
    return hashed.map(([path]) => path);
  }
  const ruleFile = archive.get(locked.file);
  if (!ruleFile || sha256(ruleFile) !== locked.hash || (target === 'trae' && locked.hash !== manifest.mergedRulesHash)) {
    throw new Error('Bundle 合并规则哈希不匹配。');
  }
  return [locked.file];
}

function validateBundle(bundle: Lock, manifest: Manifest, archive: Map<string, Buffer>, target: Target): string[] {
  if (bundle.projectSlug !== manifest.projectSlug || bundle.target !== target ||
      Object.keys(bundle.assets).length !== manifest.assets.length) throw new Error('Bundle 与项目清单不一致。');
  const rulePaths = verifyLockedRules(bundle.mergedRules, archive, manifest, target);
  const ruleFile = { trae: '.trae/rules/project_rules.md', claude: 'CLAUDE.md', generic: 'AGENTS.md' };
  if (rulePaths.some(path => target === 'cursor' ? !/^\.cursor\/rules\/project_rules(?:-[a-f0-9]{16})?\.mdc$/.test(path)
    : path !== ruleFile[target])) throw new Error('Bundle 的合并规则路径无效。');
  const prefixes: string[] = [];
  const expected = new Set(rulePaths);
  for (const asset of manifest.assets) {
    const locked = bundle.assets[asset.slug];
    const paths = layout(asset, target);
    if (asset.type === 'RULE' || !assetMatches(locked, asset) || locked?.type !== asset.type ||
        locked.installedPath !== paths.installedPath || !archive.has(paths.entry)) {
      throw new Error('Bundle 与绑定版本不一致 · ' + asset.slug);
    }
    expected.add(paths.entry);
    prefixes.push(paths.attachmentPrefix);
    locked.paths = [...archive.keys()].filter(name => name === paths.entry || name.startsWith(paths.attachmentPrefix));
  }
  for (const path of archive.keys()) {
    if (!expected.has(path) && !prefixes.some(prefix => path.startsWith(prefix))) {
      throw new Error('Bundle 包含项目清单之外的路径 · ' + path);
    }
  }
  return manifest.assets.map(asset => asset.slug);
}

export async function syncProject(api: Api, workspace: Workspace, projectSlug: string, target: Target,
                                  dryRun: boolean, force: boolean): Promise<void> {
  const projectRoute = '/api/projects/' + await api.findProject(projectSlug);
  const manifest = await api.json<Manifest>(projectRoute + '/manifest');
  const state = await workspace.load();
  const previous = startingLock(state, api, target, force);
  if (previous.projectSlug && previous.projectSlug !== projectSlug && !force) {
    throw new Error('工作区已关联其他项目，确认切换后使用 --force。');
  }
  const bundlePaths = previous.bundle?.paths ?? [];
  const remoteSlugs = new Set(manifest.assets.map(asset => asset.slug));
  const removed = (previous.bundle?.slugs ?? []).filter(slug => !remoteSlugs.has(slug));
  const changed = manifest.assets.filter(asset => !assetMatches(previous.assets[asset.slug], asset));
  const changedRules = previous.bundle?.manifestRulesHash !== manifest.mergedRulesHash;
  const drift = await workspace.drift(previous, bundlePaths);
  if (dryRun) {
    console.log('DRY-RUN · ' + projectSlug + ' / ' + target);
    if (changedRules) console.log('UPDATE · 合并规则');
    for (const asset of changed) console.log('UPDATE · ' + asset.slug + '@v' + asset.versionNo);
    for (const slug of removed) console.log('REMOVE · ' + slug);
    for (const path of drift) console.log('DRIFT · ' + path);
    return;
  }
  if (drift.length && !force) throw new Error('存在本地修改，确认覆盖后使用 --force · ' + drift.join(', '));
  if (previous.projectSlug === projectSlug && !changedRules && !changed.length && !removed.length && !drift.length) {
    console.log('项目已同步 · ' + projectSlug);
    return;
  }

  const response = await api.request(projectRoute + '/bundle?' + new URLSearchParams({ target }));
  const warning = response.headers.get('X-Asset-Warning');
  const archive = await readArchive(response);
  const lockFile = archive.get(lockName);
  if (!lockFile) throw new Error('Bundle 缺少 ai-assets.lock.json。');
  archive.delete(lockName);
  const bundle = readLockJson(lockFile.toString('utf8'));
  const slugs = validateBundle(bundle, manifest, archive, target);
  const baseline = await organizationHash(api, projectRoute);
  const current = await api.json<Manifest>(projectRoute + '/manifest');
  if (current.mergedRulesHash !== manifest.mergedRulesHash ||
      JSON.stringify(current.assets.map(asset => [asset.assetId, asset.versionNo, asset.contentHash])) !==
      JSON.stringify(manifest.assets.map(asset => [asset.assetId, asset.versionNo, asset.contentHash]))) {
    throw new Error('同步期间项目基线发生更新，请重试。');
  }
  const obsolete = new Set(previous === state.lock ? bundlePaths : Object.keys(state.lock?.files ?? {}));
  const mergedAssets = new Map(Object.entries(previous.assets));
  for (const slug of new Set([...(previous.bundle?.slugs ?? []), ...slugs])) {
    for (const path of mergedAssets.get(slug)?.paths ?? []) obsolete.add(path);
    mergedAssets.delete(slug);
  }
  for (const [slug, old] of mergedAssets) {
    if (!old.paths?.some(path => archive.has(path))) continue;
    if (!force) throw new Error('项目 Bundle 与单独安装的资产共享路径 · ' + slug);
    for (const path of old.paths) obsolete.add(path);
    mergedAssets.delete(slug);
  }
  for (const [slug, asset] of Object.entries(bundle.assets)) mergedAssets.set(slug, asset);
  for (const path of archive.keys()) obsolete.delete(path);
  const next: Lock = { ...bundle, server: api.url, syncedAt: new Date().toISOString(), assets: Object.fromEntries(mergedAssets),
    files: fileHashes(previous, obsolete, archive), bundle: { slugs, paths: [...archive.keys()],
      manifestRulesHash: manifest.mergedRulesHash, organizationRequiredHash: baseline } };
  await workspace.install(state, next, archive, obsolete, force);
  if (warning === 'rules-size-exceeds-recommended-20kb') {
    const text = '提示 · TRAE 合并规则超过 18 KB，建议拆分或精简。';
    console.error(process.stderr.isTTY ? '\u001b[33m' + text + '\u001b[0m' : text);
  }
  console.log('已同步 · ' + projectSlug + '（' + slugs.length + ' 个绑定资产）');
}

export async function status(api: Api, workspace: Workspace, strict: boolean): Promise<number> {
  const { lock } = await workspace.load();
  if (!lock) throw new Error('当前工作区没有 ai-assets.lock.json。');
  if (lock.server !== api.url) throw new Error('当前平台地址与锁文件中的 server 不一致。');
  const drift = await workspace.drift(lock);
  for (const path of drift) console.log('DRIFT · ' + path);
  let mandatoryOutdated = false;
  let unverified = !lock.files;
  if (lock.projectSlug) {
    const route = '/api/projects/' + await api.findProject(lock.projectSlug);
    const manifest = await api.json<Manifest>(route + '/manifest');
    if (manifest.mergedRulesHash !== lock.bundle?.manifestRulesHash) console.log('OUTDATED · 合并规则');
    if (lock.bundle) {
      mandatoryOutdated = lock.bundle.organizationRequiredHash !== await organizationHash(api, route);
      if (mandatoryOutdated) console.log('OUTDATED REQUIRED · 组织级强制规则');
    } else {
      unverified = true;
    }
    for (const asset of manifest.assets) {
      if (!assetMatches(lock.assets[asset.slug], asset)) console.log('OUTDATED · ' + asset.slug + ' 项目绑定 v' + asset.versionNo);
      else if (asset.outdated) console.log('OUTDATED · ' + asset.slug + ' 可升级至 v' + asset.latestVersionNo);
    }
    const bound = new Set(manifest.assets.map(asset => asset.slug));
    for (const slug of lock.bundle?.slugs ?? []) if (!bound.has(slug)) console.log('OUTDATED · ' + slug + ' 已解绑');
  }
  const projectAssets = new Set(lock.bundle?.slugs ?? (lock.projectSlug ? Object.keys(lock.assets) : []));
  for (const [slug, local] of Object.entries(lock.assets)) {
    if (projectAssets.has(slug)) continue;
    const found = await api.findAsset(slug, true);
    if (!found) console.log('UNAVAILABLE · ' + slug);
    else if (found.latest && found.latest > local.versionNo) {
      const route = '/api/assets/' + found.asset.id + '/rule-items?versionNo=' + found.latest;
      const required = found.asset.type === 'RULE' && found.asset.scope === 'ORGANIZATION' &&
        (await api.json<RuleItem[]>(route)).some(rule => rule.level === 'REQUIRED');
      mandatoryOutdated ||= required;
      console.log((required ? 'OUTDATED REQUIRED' : 'OUTDATED') + ' · ' + slug + ' 可升级至 v' + found.latest);
    }
  }
  if (unverified) console.log('UNVERIFIED · 请重新同步以建立工作区文件哈希。');
  if (!drift.length && !mandatoryOutdated && !unverified) {
    console.log(lock.projectSlug ? 'OK · 文件校验通过，组织级强制规则已同步。' : 'OK · 文件校验通过。');
  }
  return strict && (drift.length > 0 || mandatoryOutdated || unverified) ? 1 : 0;
}
