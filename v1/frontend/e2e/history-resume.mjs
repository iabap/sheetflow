// Run from frontend after npm run build. The browser uses a synthetic API.
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { chromium } from 'playwright-core'

const letter = {
  group: 'A', customer: '001', name: '合成客户', blocked: false,
  arLines: [], ledgerLines: [], ledgerRows: 0, balance: '10.00', ledgerNet: '0.00',
}
const preview = {
  id: 'partial', businessNo: 'DEMO-01', version: 1, subjectName: '合成主体',
  cutoff: '2026-10-31', status: 'PREVIEW', allOrNothing: false, eligibleCount: 1, letterCount: 2,
  eligibleAmount: '10.00', report: {
    letters: [letter, { ...letter, group: 'B', blocked: true }],
    issues: [], eligibleTotal: '10.00', blockedTotal: '10.00', sourceTotal: '20.00',
  },
}
const strict = { ...preview, id: 'strict', businessNo: 'DEMO-02', allOrNothing: true }
let partial = preview
const generatedIds = []

const browser = await chromium.launch({ channel: process.env.SHEETFLOW_BROWSER_CHANNEL || process.env.XZF_BROWSER_CHANNEL || 'msedge' })
try {
  const page = await browser.newPage()
  page.setDefaultTimeout(5000)
  const errors = []
  page.on('pageerror', error => errors.push(error.message))
  await page.route('http://history.invalid/**', async route => {
    const url = new URL(route.request().url())
    const pathname = url.pathname
    if (pathname === '/api/access') return route.fulfill({ json: { operators: ['DEMO'], publishers: [] } })
    if (pathname === '/api/batches') {
      const status = url.searchParams.get('status')
      return route.fulfill({ json: [partial, strict].filter(batch => !status || batch.status === status) })
    }
    if (pathname === '/api/batches/partial') return route.fulfill({ json: partial })
    if (pathname === '/api/batches/strict') return route.fulfill({ json: strict })
    if (pathname === '/api/csrf') return route.fulfill({ json: { headerName: 'X-CSRF-TOKEN', token: 'synthetic' } })
    if (pathname === '/api/batches/partial/generate') {
      assert.equal(route.request().method(), 'POST')
      generatedIds.push(partial.id)
      partial = { ...partial, status: 'GENERATED' }
      return route.fulfill({ json: partial })
    }
    const file = pathname === '/' ? 'index.html' : pathname.slice(1)
    if (!/^(index\.html|assets\/[\w.-]+)$/.test(file)) return route.abort()
    const contentType = file.endsWith('.js') ? 'text/javascript' : file.endsWith('.css') ? 'text/css' : 'text/html'
    return route.fulfill({ body: await readFile(`dist/${file}`), contentType })
  })

  const button = name => page.getByRole('button', { name, exact: true })
  await page.goto('http://history.invalid/#history')
  await page.getByRole('combobox', { name: '状态' }).click()
  await page.getByRole('option', { name: '已预检', exact: true }).click()
  await Promise.all([
    page.waitForResponse(response => new URL(response.url()).searchParams.get('status') === 'PREVIEW'),
    button('查询').click(),
  ])
  await button('查看批次 strict').click()
  await button('整批通过后生成').waitFor()
  assert.equal(await button('整批通过后生成').isDisabled(), true)
  assert.deepEqual(generatedIds, [])

  await button('查看批次 partial').click()
  await button('仅生成已通过的 1 封').click()
  await button('下载 ZIP').waitFor()
  await page.getByRole('heading', { name: '生成结果' }).waitFor()
  await button('查看批次 partial').waitFor({ state: 'hidden' })
  assert.deepEqual(generatedIds, ['partial'])

  await page.reload()
  await button('查看批次 partial').click()
  await button('下载 ZIP').waitFor()
  assert.deepEqual(errors, [])
  console.log('PASS history resumes the saved batch, respects its locked rule and persists the generated state')
} finally {
  await browser.close()
}
