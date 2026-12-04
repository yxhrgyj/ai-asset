import { randomUUID } from 'node:crypto';
import { mkdir, readFile, rename, rm, writeFile } from 'node:fs/promises';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';

export type AssetType = 'SKILL' | 'RULE' | 'DOCUMENT' | 'MCP_CONFIG';
export type Target = 'trae' | 'claude' | 'cursor' | 'generic';
export interface Asset {
  id: string;
  slug: string;
  name: string;
  type: AssetType;
  scope: 'ORGANIZATION' | 'TECH_STACK' | 'PROJECT';
  techStack: string | null;
  summary: string | null;
}
export interface Version {
  id: string;
  versionNo: number;
  status: string;
  contentHash: string | null;
}
export interface Attachment {
  id: string;
  relativePath: string;
  sizeBytes: number;
  contentHash: string;
}
export interface Detail {
  asset: Asset;
  currentVersion: Version | null;
  body: string | null;
  files: Attachment[];
  canEdit: boolean;
}
export interface RuleItem {
  ruleKey: string;
  title: string;
  body: string;
  level: 'REQUIRED' | 'RECOMMENDED';
  pathGlobs: string[];
  sortOrder: number;
}
export interface MergedRule extends RuleItem {
  sourceScope: 'ORGANIZATION' | 'TECH_STACK' | 'PROJECT';
  sourceAssetId: string;
  sourceVersionNo: number;
}
export interface AssetPage {
  items: Asset[];
  total: number;
  latestVersionNos?: Record<string, number>;
}
export interface ManifestAsset {
  assetId: string;
  type: AssetType;
  slug: string;
  versionNo: number;
  latestVersionNo: number | null;
  contentHash: string;
  outdated: boolean;
}
export interface Manifest {
  projectSlug: string;
  mergedRulesHash: string;
  assets: ManifestAsset[];
}

interface Credentials {
  url: string;
  token: string;
}

const requestTimeout = 120_000;

export class Api {
  readonly url: string;
  private readonly token: string;

  constructor(credentials: Credentials) {
    const url = new URL(credentials.url);
    if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.hash || url.search) {
      throw new Error('平台地址必须为不带凭据或查询参数的 HTTP(S) URL。');
    }
    if (!/^aia_[A-Za-z0-9_-]{43}$/.test(credentials.token)) {
      throw new Error('个人访问令牌格式无效。');
    }
    this.url = url.href.replace(/\/+$/, '');
    this.token = credentials.token;
  }

  async request(path: string, init: RequestInit = {}): Promise<Response> {
    const headers = new Headers(init.headers);
    headers.set('Authorization', 'Bearer ' + this.token);
    const response = await fetch(this.url + path, {
      ...init, headers, redirect: 'error', signal: AbortSignal.timeout(requestTimeout),
    });
    if (!response.ok) {
      let message: string | undefined;
      if (response.headers.get('content-type')?.includes('application/json')) {
        const error: { message?: string } = await response.json().catch(() => ({}));
        message = error.message;
      }
      throw new Error('HTTP ' + response.status + ' ' + path.split('?')[0] + (message ? ' · ' + message : ''));
    }
    return response;
  }

  async json<T>(path: string, method = 'GET', payload?: unknown): Promise<T> {
    const response = await this.request(path, {
      method, headers: payload === undefined ? undefined : { 'Content-Type': 'application/json' },
      body: payload === undefined ? undefined : JSON.stringify(payload),
    });
    return await response.json() as T;
  }

  async list(params: Record<string, string>): Promise<AssetPage> {
    return this.json<AssetPage>('/api/assets?' + new URLSearchParams(params));
  }

  async findAsset(slug: string, publishedOnly: boolean): Promise<{ asset: Asset; latest?: number } | undefined> {
    const page = await this.list({ slug, publishedOnly: String(publishedOnly), size: '1' });
    const asset = page.items.find(item => item.slug === slug);
    return asset && { asset, latest: page.latestVersionNos?.[asset.id] };
  }

  async findProject(slug: string): Promise<string> {
    const projects = await this.json<{ id: string; slug: string }[]>('/api/projects');
    const project = projects.find(candidate => candidate.slug === slug);
    if (!project) throw new Error('项目不存在或无权访问 · ' + slug);
    return project.id;
  }
}

function configPath(): string {
  return process.env.AI_ASSET_CONFIG || join(homedir(), '.ai-asset', 'config.json');
}

export async function loadCredentials(overrides: Partial<Credentials> = {}): Promise<Credentials> {
  let stored: Partial<Credentials> = {};
  const urlOverride = overrides.url || process.env.AI_ASSET_URL;
  const tokenOverride = overrides.token || process.env.AI_ASSET_TOKEN;
  if (!urlOverride || !tokenOverride) {
    try {
      stored = JSON.parse(await readFile(configPath(), 'utf8')) as Partial<Credentials>;
    } catch (error) {
      if (!isMissing(error)) throw new Error('无法读取 AI 资产登录配置。');
    }
  }
  const url = urlOverride || stored?.url;
  const token = tokenOverride || stored?.token;
  if (typeof url !== 'string' || typeof token !== 'string' || !url || !token) {
    throw new Error('请先登录，或设置 AI_ASSET_URL 和 AI_ASSET_TOKEN。');
  }
  return { url, token };
}

export async function saveCredentials(credentials: Credentials): Promise<void> {
  const path = configPath();
  await mkdir(dirname(path), { recursive: true, mode: 0o700 });
  await writeAtomic(path, JSON.stringify(credentials, null, 2) + '\n', 0o600);
}

export async function writeAtomic(path: string, data: string | Uint8Array, mode?: number): Promise<void> {
  const temporary = path + '.' + randomUUID() + '.tmp';
  try {
    await writeFile(temporary, data, { flag: 'wx', mode });
    await rename(temporary, path);
  } finally {
    await rm(temporary, { force: true });
  }
}

export function isMissing(error: unknown): boolean {
  return (error as NodeJS.ErrnoException | null)?.code === 'ENOENT';
}
