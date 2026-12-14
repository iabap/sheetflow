import test from 'node:test'
import assert from 'node:assert/strict'
import {appendReplacement,templateRequest,JXLS} from '../src/templateProtocol.js'

const file = new File(['synthetic'],'样本.xlsx')
test('validation, preview and publishing always use the current template format', async () => {
  const check = templateRequest(42,file)
  const preview = templateRequest(42,file,0)
  const publish = new FormData()
  await appendReplacement(publish,{file,valid:true},true)
  for (const body of [check,preview,publish]) {
    assert.equal(body.get('templateMode'),JXLS)
    assert.equal(body.get('template'),file)
  }
  assert.equal(preview.get('rows'),'0')
  assert.equal(check.has('rows'),false)
})

test('apply the standard template to profiles without a current template', async () => {
  const body = new FormData()
  await appendReplacement(body,{},false,async()=>file)
  assert.equal(body.get('templateMode'),JXLS)
  assert.equal(body.get('template'),file)
})

test('keep an existing template and reject unvalidated or busy replacements', async () => {
  const body = new FormData()
  await appendReplacement(body,{},true)
  assert.equal([...body].length,0)
  for (const state of [{file,valid:false},{file},{busy:true},{pending:true}]) {
    await assert.rejects(appendReplacement(body,state,true))
  }
})
