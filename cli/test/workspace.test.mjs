import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';

async function source(name) {
  const bundled = await build({ entryPoints: [fileURLToPath(new URL('../src/' + name + '.ts', import.meta.url))],
    bundle: true, platform: 'node', format: 'esm', write: false });
  return import('data:text/javascript;base64,' + Buffer.from(bundled.outputFiles[0].contents).toString('base64'));
}

test('build emits a directly runnable CLI with all commands', () => {
  const cli = fileURLToPath(new URL('../dist/cli.js', import.meta.url));
  const output = execFileSync(process.execPath, [cli, '--help'], { encoding: 'utf8' });
  for (const command of ['login', 'search', 'add', 'sync', 'status', 'check', 'publish', 'mcp-stdio']) {
    assert.match(output, new RegExp('ai-asset ' + command));
  }
});

test('ZIP paths reject traversal, drive letters and Windows reserved filenames', async () => {
  const { safePath, unzip } = await source('archive');
  assert.equal(safePath('.trae/skills/fixture/scripts/check.py'), '.trae/skills/fixture/scripts/check.py');
  for (const value of ['../outside.md', 'docs/../../outside.md', '/absolute.md', 'C:/outside.md',
    'docs\\escape.md', 'docs/aux.txt', '.trae/rules/alias.md.']) assert.throws(() => safePath(value));
  assert.throws(() => unzip(Buffer.from('invalid archive')), /ZIP/);
});

test('workspace rejects edited or unmanaged files and replaces only tracked paths when forced', async t => {
  const { Workspace, newLock, sha256 } = await source('workspace');
  const root = await mkdtemp(join(tmpdir(), 'ai-asset-workspace-test-'));
  t.after(async () => {
    assert.equal(dirname(resolve(root)), resolve(tmpdir()));
    await rm(root, { recursive: true, force: true });
  });
  const workspace = new Workspace(root);
  const previous = newLock('http://localhost:8080', 'trae');
  const first = Buffer.from('one');
  previous.files = { 'AGENTS.md': sha256(first) };
  const existing = join(root, 'AGENTS.md');
  await writeFile(existing, 'unmanaged');
  await assert.rejects(() => workspace.install({}, previous, new Map([['AGENTS.md', first]]), [], false), /--force/);
  await workspace.install({}, previous, new Map([['AGENTS.md', first]]), [], true);
  await writeFile(existing, 'edited');
  const state = await workspace.load();
  assert.deepEqual(await workspace.drift(state.lock), ['AGENTS.md']);
  const second = Buffer.from('two');
  const next = { ...previous, files: { 'AGENTS.md': sha256(second) } };
  await assert.rejects(() => workspace.install(state, next, new Map([['AGENTS.md', second]]), [], false), /--force/);
  assert.equal(await readFile(existing, 'utf8'), 'edited');
  await workspace.install(state, next, new Map([['AGENTS.md', second]]), [], true);
  assert.equal(await readFile(existing, 'utf8'), 'two');
  assert.deepEqual(await workspace.drift((await workspace.load()).lock), []);
});
