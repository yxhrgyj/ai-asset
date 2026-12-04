#!/usr/bin/env node

import { once } from 'node:events';
import { createInterface } from 'node:readline';
import { parseArgs } from 'node:util';
import { Api, loadCredentials, saveCredentials, type Target } from './api.js';
import { addAsset, status, syncProject } from './distribute.js';
import { publishAsset } from './publish.js';
import { Workspace } from './workspace.js';

const help = [
  'ai-asset login --url <url> --token <pat>',
  'ai-asset search <query> [--type SKILL|RULE|DOCUMENT|MCP_CONFIG] [--tech <stack>] [--json]',
  'ai-asset add <slug>[@vN] [--target trae|claude|cursor|generic] [--force]',
  'ai-asset sync --project <slug> [--target trae|claude|cursor|generic] [--dry-run] [--force]',
  'ai-asset status',
  'ai-asset check [--strict]',
  'ai-asset publish <path> [--slug <slug>] [--type SKILL|RULE] [--changelog <text>] [--publish]',
  'ai-asset mcp-stdio',
].join('\n');

async function main(): Promise<number> {
  const { positionals, values } = parseArgs({ allowPositionals: true, options: {
    url: { type: 'string' }, token: { type: 'string' }, type: { type: 'string' }, tech: { type: 'string' },
    target: { type: 'string' }, project: { type: 'string' }, slug: { type: 'string' }, changelog: { type: 'string' },
    json: { type: 'boolean' }, force: { type: 'boolean' }, strict: { type: 'boolean' }, publish: { type: 'boolean' },
    'dry-run': { type: 'boolean' }, help: { type: 'boolean', short: 'h' },
  } });
  const [command, ...args] = positionals;
  if (!command || values.help) {
    console.log(help);
    return 0;
  }
  const credentials = await loadCredentials(command === 'login' ? { url: values.url, token: values.token } : {});
  const api = new Api(credentials);
  const workspace = new Workspace();
  switch (command) {
    case 'login': {
      const profile = await api.json<{ username: string }>('/api/auth/me');
      await saveCredentials({ url: api.url, token: credentials.token });
      console.log('已登录 · ' + profile.username);
      break;
    }
    case 'search': {
      const type = values.type?.toUpperCase();
      if (type && !['RULE', 'SKILL', 'DOCUMENT', 'MCP_CONFIG'].includes(type)) throw new Error('--type 无效。');
      const params: Record<string, string> = { publishedOnly: 'true', size: '20' };
      if (args.length) params.q = args.join(' ');
      if (type) params.type = type;
      if (values.tech) params.techStack = values.tech;
      const result = await api.list(params);
      const rows = result.items.map(asset => ({ slug: asset.slug, type: asset.type,
        versionNo: result.latestVersionNos?.[asset.id], summary: asset.summary ?? '' }));
      if (values.json) console.log(JSON.stringify(rows));
      else {
        console.log('SLUG\tTYPE\tVERSION\tSUMMARY');
        for (const row of rows) console.log([row.slug, row.type, 'v' + row.versionNo, row.summary.replace(/\s+/g, ' ')].join('\t'));
      }
      break;
    }
    case 'add':
      await addAsset(api, workspace, oneArg(args, '资产 slug'), targetOf(values.target), !!values.force);
      break;
    case 'sync':
      if (!values.project) throw new Error('请指定 --project <slug>。');
      await syncProject(api, workspace, values.project, targetOf(values.target), !!values['dry-run'], !!values.force);
      break;
    case 'status':
    case 'check':
      return status(api, workspace, command === 'check' && !!values.strict);
    case 'publish': {
      const type = values.type?.toUpperCase() ?? 'SKILL';
      if (type !== 'SKILL' && type !== 'RULE') throw new Error('publish 仅支持 SKILL 和 RULE。');
      await publishAsset(api, oneArg(args, '发布路径'), {
        slug: values.slug, type, changelog: values.changelog, publish: !!values.publish,
      });
      break;
    }
    case 'mcp-stdio':
      await bridge(api);
      break;
    default:
      throw new Error('未知命令 · ' + command + '，使用 --help 查看用法。');
  }
  return 0;
}

function oneArg(args: string[], label: string): string {
  if (args.length !== 1 || !args[0]) throw new Error('请提供一个' + label + '。');
  return args[0];
}

function targetOf(value = 'trae'): Target {
  if (value === 'trae' || value === 'claude' || value === 'cursor' || value === 'generic') return value;
  throw new Error('--target 仅支持 trae、claude、cursor 和 generic。');
}

async function bridge(api: Api): Promise<void> {
  const lines = createInterface({ input: process.stdin, crlfDelay: Infinity });
  for await (const line of lines) {
    if (!line.trim()) continue;
    let request: unknown;
    try {
      request = JSON.parse(line);
    } catch {
      await rpcOutput(rpcError(null, -32700, 'Parse error'));
      continue;
    }
    try {
      const response = await api.request('/api/mcp', { method: 'POST',
        headers: { Accept: 'application/json, text/event-stream', 'Content-Type': 'application/json', 'X-Client-Tool': 'trae' },
        body: line });
      if (response.status === 202 || response.status === 204) continue;
      if (response.headers.get('content-type')?.includes('text/event-stream')) {
        for (const event of (await response.text()).split(/\r?\n\r?\n/)) {
          const data = event.split(/\r?\n/).filter(value => value.startsWith('data:'))
            .map(value => value.slice(5).trimStart()).join('\n');
          if (data) await rpcOutput(JSON.parse(data));
        }
      } else {
        await rpcOutput(await response.json());
      }
    } catch (error) {
      console.error('MCP 转发失败 · ' + message(error));
      const requests: unknown[] = Array.isArray(request) ? request : [request];
      const replies = requests.flatMap(item => {
        if (!item || typeof item !== 'object' || !('id' in item)) return [];
        const id = typeof item.id === 'number' || typeof item.id === 'string' ? item.id : null;
        return [rpcError(id, -32603, 'MCP transport error')];
      });
      if (replies.length) await rpcOutput(Array.isArray(request) ? replies : replies[0]);
    }
  }
}

function rpcError(id: string | number | null, code: number, message: string) {
  return { jsonrpc: '2.0', id, error: { code, message } };
}

async function rpcOutput(payload: unknown): Promise<void> {
  const messages: unknown[] = Array.isArray(payload) ? payload : [payload];
  if (!messages.length || messages.some(item => !item || typeof item !== 'object' ||
      !('jsonrpc' in item) || item.jsonrpc !== '2.0' ||
      !(('method' in item && typeof item.method === 'string') || ('id' in item && ('result' in item || 'error' in item))))) {
    throw new Error('服务端返回了无效的 JSON-RPC 消息。');
  }
  if (!process.stdout.write(JSON.stringify(payload) + '\n')) await once(process.stdout, 'drain');
}

function message(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

main().then(code => { process.exitCode = code; }).catch(error => {
  console.error(message(error));
  process.exitCode = 1;
});
