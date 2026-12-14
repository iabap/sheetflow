import test from 'node:test'
import assert from 'node:assert/strict'
import { normalizeAccounts, parseColumns, serializeColumns } from '../src/columns.js'

test('default mappings omit every override and preserve compatible backend defaults', () => {
  const columns = parseColumns()
  assert.equal(Object.keys(columns).length, 20)
  assert.equal(serializeColumns(columns), '{}')
})

test('supported overrides round-trip and account codes remain strings', () => {
  const columns = parseColumns('{"ar.group":" 自定义分组 ","ledger.text":"摘要","ar.zone":"业务片区","ledger.type":"凭证类别"}')
  assert.deepEqual(JSON.parse(serializeColumns(columns)), { 'ar.group': '自定义分组', 'ledger.text': '摘要', 'ar.zone': '业务片区', 'ledger.type': '凭证类别' })
  assert.equal(normalizeAccounts('0010， 2204010020,,  00 '), '0010,2204010020,00')
})

test('invalid saved mappings are not silently reset', () => {
  assert.throws(() => parseColumns('[]'), /JSON 对象/)
  assert.throws(() => parseColumns('{"ar.balance":1}'), /表头文本/)
})
