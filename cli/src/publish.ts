import { lstat, readFile, readdir } from 'node:fs/promises';
import { basename, dirname, join, resolve } from 'node:path';
import { type Api, type Asset, type Detail, type RuleItem, type Version } from './api.js';
import { safePath } from './archive.js';
import { sha256 } from './workspace.js';

interface Options {
  slug?: string;
  type: 'SKILL' | 'RULE';
  changelog?: string;
  publish: boolean;
}
interface LocalFile { filename: string; path: string; hash: string }
const ignored = new Set(['.git', 'node_modules', '__pycache__', '.DS_Store']);
const maxFileBytes = 10 * 1024 * 1024;

export async function publishAsset(api: Api, inputPath: string, options: Options): Promise<void> {
  const input = resolve(inputPath);
  const inputInfo = await lstat(input);
  if (inputInfo.isSymbolicLink() || (!inputInfo.isDirectory() && !inputInfo.isFile())) {
    throw new Error('发布路径必须是普通文件或目录。');
  }
  const base = inputInfo.isDirectory() ? input : dirname(input);
  const entry = inputInfo.isFile() ? input : await entryFile(base, options.type);
  if (options.type === 'SKILL' && basename(entry).toUpperCase() !== 'SKILL.MD') {
    throw new Error('SKILL 入口文件必须为 SKILL.md。');
  }
  const entryInfo = await lstat(entry);
  if (!entryInfo.isFile() || entryInfo.isSymbolicLink()) throw new Error('入口必须是普通 Markdown 文件。');
  const markdown = new TextDecoder('utf-8', { fatal: true }).decode(await readFile(entry));
  const source = readMetadata(markdown);
  const slug = normalizeSlug(options.slug ?? source.name ?? basename(inputInfo.isDirectory() || options.type === 'SKILL'
    ? base : entry, inputInfo.isDirectory() || options.type === 'SKILL' ? undefined : '.md'));
  const name = source.name || /^#\s+(.+)$/m.exec(source.body)?.[1]?.trim() || slug;
  const packaged = inputInfo.isDirectory() || options.type === 'SKILL';
  const localFiles = packaged ? await scanPackage(base, entry) : [];
  const found = await api.findAsset(slug, false);
  let asset: Asset;
  if (found) {
    if (found.asset.type !== options.type) throw new Error('已有资产的类型不同 · ' + slug);
    asset = found.asset;
  } else {
    asset = await api.json<Asset>('/api/assets', 'POST', { slug, name, type: options.type, summary: source.description });
  }
  const route = '/api/assets/' + asset.id;
  let detail = await api.json<Detail>(route);
  if (!detail.canEdit) throw new Error('当前令牌无权编辑该资产 · ' + slug);
  if (asset.name !== name || (source.description !== undefined && asset.summary !== source.description)) {
    await api.json<Asset>(route, 'PATCH', { name, summary: source.description });
  }
  if (detail.currentVersion?.status !== 'DRAFT') {
    await api.json<Version>(route + '/versions', 'POST');
    detail = await api.json<Detail>(route);
  }
  const draft = await api.json<Version>(route + '/draft', 'PUT', { body: source.body, changelog: options.changelog });
  if (options.type === 'RULE') {
    const parsed = await api.json<RuleItem[]>(route + '/draft/parse-rules', 'POST');
    if (parsed.length) await api.json<RuleItem[]>(route + '/draft/rule-items', 'PUT', parsed);
  }

  const remote = new Map(detail.files.map(file => [file.relativePath, file]));
  for (const file of localFiles) {
    const existing = remote.get(file.path);
    remote.delete(file.path);
    if (existing?.contentHash === file.hash) continue;
    const content = await readFile(file.filename);
    if (sha256(content) !== file.hash) throw new Error('发布期间本地附件发生变化，请重试 · ' + file.path);
    if (existing) await api.request(route + '/files/' + existing.id, { method: 'DELETE' });
    const form = new FormData();
    form.append('path', file.path);
    form.append('file', new Blob([new Uint8Array(content)], { type: 'application/octet-stream' }), basename(file.filename));
    await api.request(route + '/files', { method: 'POST', body: form });
  }
  if (packaged) {
    for (const extra of remote.values()) await api.request(route + '/files/' + extra.id, { method: 'DELETE' });
  }
  if (options.publish) {
    const published = await api.json<Version>(route + '/publish', 'POST');
    console.log('已发布 · ' + slug + '@v' + published.versionNo);
  } else {
    console.log('已保存草稿 · ' + slug + '@v' + draft.versionNo);
  }
}

async function entryFile(directory: string, type: Options['type']): Promise<string> {
  const entries = await readdir(directory);
  const expected = type === 'SKILL' ? ['SKILL.MD'] : ['RULE.MD', 'README.MD'];
  for (const name of expected) {
    const found = entries.find(entry => entry.toUpperCase() === name);
    if (found) return join(directory, found);
  }
  throw new Error(type === 'SKILL' ? '目录中缺少 SKILL.md。' : '目录中缺少 RULE.md 或 README.md。');
}

async function scanPackage(root: string, primary: string): Promise<LocalFile[]> {
  const files: LocalFile[] = [];
  async function visit(directory: string, parent: string): Promise<void> {
    const entries = await readdir(directory, { withFileTypes: true });
    for (const entry of entries.sort((left, right) => left.name.localeCompare(right.name))) {
      if (ignored.has(entry.name)) continue;
      const filename = join(directory, entry.name);
      if (filename === primary) continue;
      const path = safePath(parent + entry.name);
      if (entry.isDirectory()) {
        await visit(filename, path + '/');
      } else if (entry.isFile()) {
        const info = await lstat(filename);
        if (info.size < 1 || info.size > maxFileBytes) throw new Error('附件必须非空且不超过 10 MB · ' + path);
        files.push({ filename, path, hash: sha256(await readFile(filename)) });
      } else {
        throw new Error('附件路径必须是普通文件或目录 · ' + path);
      }
    }
  }
  await visit(root, '');
  return files;
}

function normalizeSlug(value: string): string {
  const slug = value.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/(^-+)|(-+$)/g, '').slice(0, 80);
  if (!slug) throw new Error('请使用 --slug 指定包含字母或数字的资产标识。');
  return slug;
}

function readMetadata(markdown: string): { body: string; name?: string; description?: string } {
  const frontmatter = /^---[ \t]*\r?\n([\s\S]*?)\r?\n(?:---|\.\.\.)[ \t]*(?:\r?\n|$)/.exec(markdown);
  const result: { body: string; name?: string; description?: string } = { body: markdown };
  if (!frontmatter?.[1]) return result;
  result.body = markdown.slice(frontmatter[0].length);
  const lines = frontmatter[1].split(/\r?\n/);
  for (let index = 0; index < lines.length; index++) {
    const field = /^(name|description):\s*(.*)$/.exec(lines[index]!);
    if (!field) continue;
    const key = field[1] as 'name' | 'description';
    let value = field[2]!.trim();
    if (/^[|>][-+]?(?:\s+#.*)?$/.test(value)) {
      const block: string[] = [];
      while (index + 1 < lines.length && /^\s/.test(lines[index + 1]!)) block.push(lines[++index]!.trim());
      value = block.join(value.startsWith('|') ? '\n' : ' ');
    } else {
      const doubleQuoted = /^("(?:[^"\\]|\\.)*")(?:\s+#.*)?$/.exec(value);
      const singleQuoted = /^'((?:[^']|'')*)'(?:\s+#.*)?$/.exec(value);
      if (doubleQuoted) value = JSON.parse(doubleQuoted[1]!) as string;
      else if (singleQuoted) value = singleQuoted[1]!.replace(/''/g, "'");
      else value = value.replace(/\s+#.*$/, '');
    }
    result[key] = value;
  }
  return result;
}
