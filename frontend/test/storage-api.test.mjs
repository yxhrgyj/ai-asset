import assert from 'node:assert/strict'
import test from 'node:test'
import { storageApi } from '../src/api/storage.ts'

test('storage API preserves UNC paths and uses authenticated admin endpoints', async () => {
  const calls = []
  const originalFetch = globalThis.fetch
  const path = '\\\\NAS\\共享目录\\AI 附件'
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init })
    return Response.json({ path, configured: true, historicalPaths: [], serverPlatform: 'WINDOWS', updatedAt: null })
  }
  try {
    assert.equal((await storageApi.get()).path, path)
    assert.equal((await storageApi.test(path)).path, path)
    assert.equal((await storageApi.save(path)).path, path)
    assert.deepEqual(calls.map(({ url, init }) => [url, init.method]), [
      ['/api/admin/storage', 'GET'], ['/api/admin/storage/test', 'POST'], ['/api/admin/storage', 'PUT']
    ])
    for (const { init } of calls) assert.equal(init.credentials, 'include')
    assert.deepEqual(JSON.parse(calls[1].init.body), { path })
    assert.deepEqual(JSON.parse(calls[2].init.body), { path })
  } finally {
    globalThis.fetch = originalFetch
  }
})

test('storage API surfaces validation failures instead of returning a saved configuration', async () => {
  const originalFetch = globalThis.fetch
  globalThis.fetch = async () => Response.json({ message: '目录不存在或 NAS 尚未挂载' }, { status: 400 })
  try {
    await assert.rejects(storageApi.save('/mnt/missing'), /目录不存在或 NAS 尚未挂载/)
    await assert.rejects(storageApi.test('/mnt/missing'), /目录不存在或 NAS 尚未挂载/)
  } finally {
    globalThis.fetch = originalFetch
  }
})
