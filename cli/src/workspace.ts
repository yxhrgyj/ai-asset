import { createHash } from 'node:crypto';
import { lstat, mkdir, open, readFile, rm } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { isMissing, writeAtomic, type AssetType, type Target } from './api.js';
import { safePath } from './archive.js';

export const lockName = 'ai-assets.lock.json';
const mutexName = '.ai-assets.install.tmp';
export const sha256 = (data: string | Uint8Array): string => createHash('sha256').update(data).digest('hex');

export interface LockedAsset {
  assetId: string;
  type?: AssetType;
  versionNo: number;
  contentHash: string;
  installedPath: string;
  paths?: string[];
}
export interface LockedRules {
  file: string | null;
  hash: string;
  files?: Record<string, string>;
}
export interface Lock {
  schemaVersion: 1;
  server: string;
  target: Target;
  projectSlug?: string;
  syncedAt: string;
  mergedRules?: LockedRules;
  assets: Record<string, LockedAsset>;
  files?: Record<string, string>;
  bundle?: { paths: string[]; slugs: string[]; manifestRulesHash: string; organizationRequiredHash: string };
}

export interface LockState { lock?: Lock; raw?: string }

export function newLock(server: string, target: Target): Lock {
  return { schemaVersion: 1, server, target, syncedAt: new Date().toISOString(), assets: {}, files: {} };
}

export function readLockJson(text: string): Lock {
  const lock = JSON.parse(text) as Lock;
  if (!lock || lock.schemaVersion !== 1 || typeof lock.server !== 'string' ||
      !['trae', 'claude', 'cursor', 'generic'].includes(lock.target) ||
      !lock.assets || typeof lock.assets !== 'object' || Array.isArray(lock.assets)) {
    throw new Error('ai-assets.lock.json 的结构或版本无效。');
  }
  for (const [slug, asset] of Object.entries(lock.assets)) {
    if (!asset || typeof asset.assetId !== 'string' || !Number.isInteger(asset.versionNo) || asset.versionNo < 1 ||
        typeof asset.contentHash !== 'string' || typeof asset.installedPath !== 'string') {
      throw new Error('锁文件的资产记录无效 · ' + slug);
    }
    managedPath(asset.installedPath.replace(/\/$/, ''));
    asset.paths?.forEach(managedPath);
  }
  if (lock.files) {
    assertUniquePaths(Object.keys(lock.files));
    for (const hash of Object.values(lock.files)) {
      if (typeof hash !== 'string' || !/^[a-f0-9]{64}$/.test(hash)) throw new Error('锁文件含无效的文件哈希。');
    }
  }
  lock.bundle?.paths.forEach(managedPath);
  return lock;
}

export function assertUniquePaths(paths: Iterable<string>): void {
  const files = new Set<string>();
  const directories = new Set<string>();
  for (const path of paths) {
    const normalized = managedPath(path).toLowerCase();
    if (files.has(normalized) || directories.has(normalized)) throw new Error('安装路径冲突 · ' + path);
    files.add(normalized);
    for (let index = normalized.indexOf('/'); index >= 0; index = normalized.indexOf('/', index + 1)) {
      const directory = normalized.slice(0, index);
      if (files.has(directory)) throw new Error('安装路径冲突 · ' + path);
      directories.add(directory);
    }
  }
}

function managedPath(path: string): string {
  safePath(path);
  if (path.split('/').some(part => part.toLowerCase() === '.git') ||
      [lockName, mutexName].includes(path.toLowerCase())) {
    throw new Error('禁止覆盖工作区内部文件 · ' + path);
  }
  return path;
}

export class Workspace {
  constructor(readonly root = process.cwd()) {}

  async load(): Promise<LockState> {
    const raw = (await this.read(lockName))?.toString('utf8');
    return raw === undefined ? {} : { raw, lock: readLockJson(raw) };
  }

  async drift(lock: Lock, paths = Object.keys(lock.files ?? {})): Promise<string[]> {
    const drift: string[] = [];
    for (const path of paths) {
      const previous = lock.files?.[path];
      if (!previous) continue;
      const bytes = await this.read(path);
      if (bytes === undefined || sha256(bytes) !== previous) drift.push(path);
    }
    return drift;
  }

  async install(state: LockState, next: Lock, incoming: Map<string, Buffer>,
                obsolete: Iterable<string>, force: boolean): Promise<void> {
    assertUniquePaths(Object.keys(next.files ?? {}));
    const guard = join(this.root, mutexName);
    let handle;
    try {
      handle = await open(guard, 'wx', 0o600);
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code === 'EEXIST') {
        throw new Error('该工作区已有安装任务正在执行。');
      }
      throw error;
    }
    try {
      if ((await this.load()).raw !== state.raw) throw new Error('锁文件在取用期间已更新，请重试。');
      const changes = await this.plan(state.lock, incoming, obsolete, force);
      const applied: typeof changes = [];
      try {
        for (const change of changes) {
          await this.change(change.path, change.after);
          applied.push(change);
        }
        await writeAtomic(join(this.root, lockName), JSON.stringify(next, null, 2) + '\n');
      } catch (error) {
        const failed: string[] = [];
        for (const change of applied.reverse()) {
          try {
            await this.change(change.path, change.before);
          } catch {
            failed.push(change.path);
          }
        }
        if (failed.length) throw new Error('安装失败且有文件无法回滚 · ' + failed.join(', '), { cause: error });
        throw error;
      }
    } finally {
      await handle.close();
      await rm(guard, { force: true });
    }
  }

  private async plan(previous: Lock | undefined, incoming: Map<string, Buffer>,
                     obsolete: Iterable<string>, force: boolean) {
    const wanted = new Map<string, Buffer | undefined>();
    for (const path of obsolete) wanted.set(managedPath(path), undefined);
    for (const [path, bytes] of incoming) wanted.set(managedPath(path), bytes);
    const changes: { path: string; before?: Buffer; after?: Buffer }[] = [];
    const conflicts: string[] = [];
    for (const [path, after] of wanted) {
      const before = await this.read(path);
      if (before && after && before.equals(after) || !before && !after) continue;
      const baseline = previous?.files?.[path];
      const current = before && sha256(before);
      if (baseline !== current && !force) conflicts.push(path);
      changes.push({ path, before, after });
    }
    if (conflicts.length) {
      throw new Error('以下本地文件已有改动，确认覆盖后使用 --force · ' + conflicts.join(', '));
    }
    return changes;
  }

  private async inspect(path: string): Promise<string> {
    const parts = safePath(path).split('/');
    let destination = this.root;
    for (const [index, part] of parts.entries()) {
      destination = join(destination, part);
      try {
        const entry = await lstat(destination);
        const valid = index === parts.length - 1 ? entry.isFile() : entry.isDirectory();
        if (!valid || entry.isSymbolicLink()) throw new Error('安装路径不是普通文件或目录 · ' + path);
      } catch (error) {
        if (!isMissing(error)) throw error;
      }
    }
    return destination;
  }

  private async read(path: string): Promise<Buffer | undefined> {
    try {
      return await readFile(await this.inspect(path));
    } catch (error) {
      if (isMissing(error)) return undefined;
      throw error;
    }
  }

  private async change(path: string, bytes?: Buffer): Promise<void> {
    const destination = await this.inspect(path);
    if (!bytes) {
      await rm(destination, { force: true });
      return;
    }
    await mkdir(dirname(destination), { recursive: true });
    await writeAtomic(destination, bytes);
  }
}
