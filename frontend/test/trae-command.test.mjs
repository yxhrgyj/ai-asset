import assert from 'node:assert/strict'
import test from 'node:test'
import { shellArg } from '../src/lib/trae.ts'

test('TRAE command arguments stay pasteable in cmd.exe for standard URLs, slugs and PATs', () => {
  for (const value of ['https://asset.example:8443/api', 'rules/java@v2', 'aia_sample-placeholder']) {
    assert.equal(shellArg(value), value)
  }
  assert.equal(shellArg(''), "''")
  assert.equal(shellArg("one user's value"), "'one user'\\''s value'")
  assert.equal(shellArg('trailing-newline\n'), "'trailing-newline\n'")
})
