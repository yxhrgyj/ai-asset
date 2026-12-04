import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { mkdir, mkdtemp, readFile, rm, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const cli = fileURLToPath(new URL('../dist/cli.js', import.meta.url));
const server = process.env.AI_ASSET_E2E_URL?.replace(/\/+$/, '');
const username = process.env.AI_ASSET_E2E_USERNAME;
const password = process.env.AI_ASSET_E2E_PASSWORD;

test('login, publish, search, add, sync, check and MCP stdio against Spring Boot', { timeout: 90_000 }, async t => {
  assert.ok(server && username && password, 'Provide the E2E test server and admin credentials.');
  const temp = await mkdtemp(join(tmpdir(), 'ai-asset-cli-test-'));
  t.after(async () => {
    assert.equal(dirname(resolve(temp)), resolve(tmpdir()));
    await rm(temp, { recursive: true, force: true });
  });
  const source = join(temp, 'source');
  const standalone = join(temp, 'standalone');
  const synced = join(temp, 'synced');
  const config = join(temp, 'credentials.json');
  await Promise.all([mkdir(source), mkdir(standalone), mkdir(synced)]);

  const login = await fetch(server + '/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username, password }),
  });
  assert.equal(login.status, 200);
  const cookie = login.headers.get('set-cookie')?.split(';')[0];
  assert.ok(cookie);
  const id = randomUUID().slice(0, 12);
  const slug = 'cli-skill-' + id;
  const ruleSlug = 'cli-rule-' + id;
  const ruleKey = 'cli.' + id.toLowerCase() + '.required';
  const projectSlug = 'cli-project-' + id;

  async function admin(path, method = 'GET', data) {
    const response = await fetch(server + path, {
      method, headers: { Cookie: cookie, 'Content-Type': 'application/json' },
      body: data === undefined ? undefined : JSON.stringify(data),
    });
    assert.ok(response.ok, path + ' returned HTTP ' + response.status);
    return response.status === 204 ? undefined : response.json();
  }

  const consume = await admin('/api/tokens', 'POST', {
    name: 'cli-e2e-consume', scopes: ['assets:read', 'projects:read', 'mcp:read'], expiresInDays: 30,
  });
  const produce = await admin('/api/tokens', 'POST', {
    name: 'cli-e2e-publish', scopes: ['assets:publish'], expiresInDays: 30,
  });
  t.after(async () => {
    await admin('/api/tokens/' + consume.id, 'DELETE');
    await admin('/api/tokens/' + produce.id, 'DELETE');
  });

  async function run(args, cwd = standalone, overrides = {}, input, expected = 0) {
    const env = { ...process.env, AI_ASSET_CONFIG: config };
    delete env.AI_ASSET_URL;
    delete env.AI_ASSET_TOKEN;
    delete env.AI_ASSET_E2E_PASSWORD;
    Object.assign(env, overrides);
    const result = await command(args, cwd, env, input);
    assert.equal(result.code, expected, args[0] + ' · ' + result.stderr);
    return result;
  }

  await run(['login'], standalone, { AI_ASSET_URL: server, AI_ASSET_TOKEN: consume.plainTextToken });
  if (process.platform !== 'win32') assert.equal((await stat(config)).mode & 0o777, 0o600);
  const asPublisher = { AI_ASSET_TOKEN: produce.plainTextToken };
  const skillBody = '---\nname: ' + slug + '\ndescription: "CLI fixture: generated documentation"\n---\n\nSee scripts/guide.py.';
  const skillFile = join(source, 'SKILL.md');
  await mkdir(join(source, 'scripts'));
  await mkdir(join(source, 'node_modules'));
  await writeFile(skillFile, skillBody);
  await writeFile(join(source, 'scripts', 'guide.py'), 'print("fixture")\n');
  await writeFile(join(source, 'node_modules', 'ignored.txt'), 'ignored');
  await writeFile(join(source, '.DS_Store'), 'ignored');

  const draft = await run(['publish', source], standalone, asPublisher);
  assert.match(draft.stdout, /已保存草稿/);
  const before = await run(['search', slug, '--json']);
  assert.equal(JSON.parse(before.stdout).length, 0);
  await writeFile(skillFile, skillBody.replace('generated documentation', 'updated documentation'));
  await run(['publish', source, '--publish', '--changelog', 'e2e'], standalone, asPublisher);
  const search = await run(['search', slug, '--type', 'SKILL', '--json']);
  assert.equal(JSON.parse(search.stdout)[0].slug, slug);
  assert.equal(JSON.parse(search.stdout)[0].versionNo, 1);

  const skills = await admin('/api/assets?slug=' + slug);
  const skill = await admin('/api/assets/' + skills.items[0].id + '?versionNo=1');
  assert.equal(skill.asset.summary, 'CLI fixture: updated documentation');
  assert.equal(skill.files.length, 1);
  const project = await admin('/api/projects', 'POST', { name: projectSlug, slug: projectSlug, techStacks: ['Java'] });
  await admin('/api/projects/' + project.id + '/assets', 'POST', { assetVersionId: skill.currentVersion.id });

  const rulePath = join(temp, 'rule.md');
  const ruleMarkdown = '# CLI organization rule\n\n## [' + ruleKey + '] 验收规则\n<!-- level: REQUIRED -->\n保持接口兼容。\n';
  await writeFile(rulePath, ruleMarkdown);
  await run(['publish', rulePath, '--type', 'RULE', '--slug', ruleSlug, '--publish'], standalone, asPublisher);

  await run(['add', slug + '@v1']);
  const addedFile = join(standalone, '.trae', 'skills', slug, 'scripts', 'guide.py');
  assert.equal(await readFile(addedFile, 'utf8'), 'print("fixture")\n');
  await run(['add', slug + '@v1']);
  await writeFile(addedFile, '# changed locally\n');
  await run(['add', slug + '@v1'], standalone, {}, undefined, 1);
  assert.equal(await readFile(addedFile, 'utf8'), '# changed locally\n');
  await run(['add', slug + '@v1', '--force']);
  assert.equal(await readFile(addedFile, 'utf8'), 'print("fixture")\n');
  await run(['add', ruleSlug + '@v1']);
  assert.match(await readFile(join(standalone, '.trae', 'rules', ruleSlug + '.md'), 'utf8'), /验收规则/);
  await run(['check', '--strict']);

  const dryRun = await run(['sync', '--project', projectSlug, '--dry-run'], synced);
  assert.match(dryRun.stdout, /DRY-RUN/);
  await assert.rejects(stat(join(synced, 'ai-assets.lock.json')), { code: 'ENOENT' });
  await run(['sync', '--project', projectSlug], synced);
  const projectRules = join(synced, '.trae', 'rules', 'project_rules.md');
  assert.match(await readFile(projectRules, 'utf8'), new RegExp(ruleKey));
  const syncedSkill = join(synced, '.trae', 'skills', slug, 'SKILL.md');
  assert.match(await readFile(syncedSkill, 'utf8'), /updated documentation/);
  const stable = await run(['sync', '--project', projectSlug], synced);
  assert.match(stable.stdout, /项目已同步/);
  await run(['status'], synced);
  await run(['check', '--strict'], synced);
  await writeFile(syncedSkill, 'local change\n');
  const changed = await run(['check', '--strict'], synced, {}, undefined, 1);
  assert.match(changed.stdout, /DRIFT/);
  await run(['sync', '--project', projectSlug], synced, {}, undefined, 1);
  await run(['sync', '--project', projectSlug, '--force'], synced);
  assert.match(await readFile(syncedSkill, 'utf8'), /updated documentation/);

  await writeFile(rulePath, ruleMarkdown.replace('保持接口兼容。', '发布新版接口约束。'));
  await run(['publish', rulePath, '--type', 'RULE', '--slug', ruleSlug, '--publish'], standalone, asPublisher);
  const requiredStale = await run(['check', '--strict'], synced, {}, undefined, 1);
  assert.match(requiredStale.stdout, /OUTDATED REQUIRED/);
  const standaloneStale = await run(['check', '--strict'], standalone, {}, undefined, 1);
  assert.match(standaloneStale.stdout, /OUTDATED REQUIRED/);
  await run(['sync', '--project', projectSlug], synced);
  await run(['check', '--strict'], synced);

  const messages = ['initialize', 'notifications/initialized', 'tools/list', 'tools/call'].map((method, index) => {
    const request = { jsonrpc: '2.0', method };
    if (index !== 1) request.id = index + 1;
    if (index === 0) request.params = { protocolVersion: '2025-03-26', capabilities: {},
      clientInfo: { name: 'cli-e2e', version: '1' } };
    if (index === 3) request.params = { name: 'get_asset', arguments: { slug } };
    return JSON.stringify(request);
  }).join('\n') + '\n';
  const bridge = await run(['mcp-stdio'], standalone, {}, messages);
  assert.equal(bridge.stderr, '');
  const replies = bridge.stdout.trim().split('\n').map(line => JSON.parse(line));
  assert.deepEqual(replies.map(reply => reply.id), [1, 3, 4]);
  assert.equal(replies[1].result.tools.length, 5);
  assert.equal(JSON.parse(replies[2].result.content[0].text).asset.slug, slug);
});

function command(args, cwd, env, input) {
  return new Promise((resolve, reject) => {
    const child = spawn(process.execPath, [cli, ...args], { cwd, env, windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] });
    let stdout = '';
    let stderr = '';
    child.stdout.setEncoding('utf8').on('data', chunk => { stdout += chunk; });
    child.stderr.setEncoding('utf8').on('data', chunk => { stderr += chunk; });
    child.once('error', reject);
    child.once('close', code => resolve({ code, stdout, stderr }));
    child.stdin.end(input);
  });
}
