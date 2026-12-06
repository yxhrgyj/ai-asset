#!/usr/bin/env node
/**
 * 驾驭工程确定性提交前自检脚本（零第三方依赖，Node 20+ 跨平台）。
 * 检查当前 Git 变更中的冲突标记、空白问题、常见凭据泄漏和调试残留。
 */
import { execFileSync } from 'node:child_process';
import { readFileSync, statSync } from 'node:fs';

function runGit(args) {
  return execFileSync('git', args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
}

const failures = [];
const warnings = [];

// 1. 检查空白与冲突标记
try {
  runGit(['diff', '--check']);
} catch (err) {
  failures.push('git diff --check 发现空白或冲突标记问题：\n' + (err.stdout || err.message));
}

// 2. 收集已修改/暂存文件
const changed = new Set(
  [
    ...runGit(['diff', '--name-only']).split(/\r?\n/),
    ...runGit(['diff', '--cached', '--name-only']).split(/\r?\n/),
  ].filter(Boolean)
);

const privateKeyMarker = '-----BEGIN ' + 'PRIVATE KEY-----';
const secretPatterns = [
  { id: 'aws-key', regex: /\bAKIA[A-Z0-9]{16}\b/ },
  { id: 'pat-token', regex: /\baia_[A-Za-z0-9_-]{43}\b/ },
  { id: 'openai-key', regex: /\bsk-[A-Za-z0-9_-]{20,}\b/ },
];

for (const file of changed) {
  let stats;
  try {
    stats = statSync(file);
  } catch {
    continue; // 已删除文件跳过
  }
  if (!stats.isFile()) continue;

  if (stats.size > 5 * 1024 * 1024) {
    warnings.push(`大文件提醒 (>5MB): ${file}`);
    continue;
  }

  const content = readFileSync(file, 'utf8');
  if (content.includes('\0')) continue; // 二进制文件跳过

  if (content.includes(privateKeyMarker)) {
    failures.push(`疑似私钥内容: ${file}`);
  }
  for (const rule of secretPatterns) {
    if (rule.regex.test(content) && !file.includes('Test') && !file.includes('.test.')) {
      failures.push(`疑似硬编码凭据 (${rule.id}): ${file}`);
    }
  }
  if (/\.(java|ts|vue)$/.test(file) && !file.includes('Test') && !file.includes('.test.')) {
    if (/\bSystem\.out\.println\s*\(/.test(content)) {
      warnings.push(`发现 System.out.println 调试残留: ${file}`);
    }
  }
}

console.log(`Checked ${changed.size} changed file(s).`);
for (const w of warnings) console.warn('[WARN]', w);
for (const f of failures) console.error('[FAIL]', f);

if (failures.length > 0) {
  process.exit(1);
}
console.log('[PASS] Pre-commit harness check passed.');
