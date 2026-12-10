import test from 'node:test'
import assert from 'node:assert/strict'
import { api, downloadName, LOGIN_PATH } from '../src/api.js'

const json = (body, status = 200) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })
const token = jsonBody => json({ headerName: 'X-CSRF-TOKEN', token: 'unit-test-only', ...jsonBody })

test('uses same-origin credentials and prompts login for 401 and redirects', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => json({}, 401))
  await assert.rejects(api.profiles, { status: 401 })
  assert.equal(LOGIN_PATH, '/login')
  const [path, options] = fetch.mock.calls[0].arguments
  assert.equal(path, '/api/profiles')
  assert.equal(options.redirect, 'manual')
  assert.equal(options.credentials, 'same-origin')
  fetch.mock.mockImplementation(async () => ({ type: 'opaqueredirect', status: 0 }))
  await assert.rejects(api.batches, { status: 401 })
})

test('fetches CSRF for each change and preserves the multipart body', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async path => path === '/api/csrf' ? token() : json({ id: 'test', status: 'PREVIEW' }))
  const body = new FormData()
  body.append('profileId', '001')
  body.append('cutoff', '2026-10-31')
  body.append('ar', new Blob(['synthetic-ar']), 'ar.xlsx')
  body.append('ledger', new Blob(['synthetic-ledger']), 'ledger.xlsx')
  assert.equal((await api.preview(body)).status, 'PREVIEW')
  await api.generate('test')
  const calls = fetch.mock.calls.map(call => call.arguments)
  assert.deepEqual(calls.map(([path]) => path), ['/api/csrf', '/api/batches', '/api/csrf', '/api/batches/test/generate'])
  assert.equal(calls[1][1].method, 'POST')
  assert.equal(calls[1][1].headers.get('X-CSRF-TOKEN'), 'unit-test-only')
  assert.equal(calls[1][1].headers.has('Content-Type'), false)
  assert.equal(calls[1][1].body, body)
  assert.equal(calls[3][1].headers.get('X-CSRF-TOKEN'), 'unit-test-only')
})

test('does not submit without CSRF, shows 403, and does not retry the POST', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => token({ token: '' }))
  await assert.rejects(() => api.generate('test'), /未取得安全令牌/)
  assert.equal(fetch.mock.callCount(), 1)
  fetch.mock.mockImplementation(async path => path === '/api/csrf' ? token() : json({}, 403))
  await assert.rejects(() => api.publish('001', new FormData()), { status: 403, message: /没有执行此操作的权限/ })
  assert.deepEqual(fetch.mock.calls.map(call => call.arguments[0]), ['/api/csrf', '/api/csrf', '/api/profiles/001/versions'])
})

test('uses batch detail and profile logo paths and rejects a non-file download', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => json({ id: '01' }))
  assert.equal(api.logo('01'), '/api/profiles/01/logo')
  assert.equal((await api.batch('01')).id, '01')
  await assert.rejects(() => api.sample('ledger'), /未返回预期的文件/)
  await assert.rejects(() => api.download('01'), /未返回预期的文件/)
  assert.deepEqual(fetch.mock.calls.map(call => call.arguments[0]), ['/api/batches/01', '/api/samples/ledger', '/api/batches/01/download'])
  assert.equal(downloadName("attachment; filename*=UTF-8''%E5%86%85%E6%B5%8B.zip", 'fallback.zip'), '内测.zip')
  assert.equal(downloadName('attachment; filename="sub/batch.zip"', 'fallback.zip'), 'sub_batch.zip')
  assert.equal(downloadName('', 'fallback.zip'), 'fallback.zip')
})
