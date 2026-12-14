import test from 'node:test'
import assert from 'node:assert/strict'
import {describeCell,groups} from '../src/processing.js'

test('every selectable field has a business explanation',()=>{
  for (const fields of Object.values(groups)) for (const key of Object.keys(fields)) {
    const [item]=describeCell('${'+key+'}')
    assert.equal(item.name,fields[key])
    assert.notEqual(item.source,'未识别字段')
    assert.ok(item.logic)
  }
})
test('column aliases, original rows and processing choices follow the draft',()=>{
  const aliases={'ar.invoiced':'开票本次发生额'}
  const cell='${c.invoicedAmount}'
  assert.match(describeCell(cell)[0].logic,/最大值/)
  const [item]=describeCell(cell,aliases,{sumInvoices:true},'equipment')
  assert.equal(item.source,'底稿 · 开票本次发生额')
  assert.match(item.logic,/逐行相加/)
  assert.match(describeCell(cell,aliases,{sumInvoices:true},'contracts')[0].logic,/不合并/)
  assert.match(describeCell('${l.text}',{}, {},'ledgers')[0].logic,/原始流水/)
  assert.equal(describeCell('致 ${customer.name} ${customer.code}').length,2)
})
