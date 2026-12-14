import test from 'node:test'
import assert from 'node:assert/strict'
import {preview,author} from '../src/platform.js'
import {applyProposal,blank} from '../src/flow.js'
import {api} from '../src/api.js'

test('serial preview respects date, padding, starting value, empty segments and exhaustion',()=>{
  const date=new Date(2026,0,2)
  const rule={dateFormat:'YYYYMMDD',prefix:'INV',rangeStart:100,rangeEnd:105,padWidth:5,currentValue:0,separator:'-'}
  assert.equal(preview(rule,date),'INV-20260102-00100')
  assert.equal(preview({...rule,dateFormat:'YYYYMM',currentValue:101},date),'INV-202601-00102')
  assert.equal(preview({...rule,dateFormat:'NONE',prefix:'',padWidth:1},date),'100')
  assert.equal(preview({...rule,currentValue:105},date),'号段已用完')
})
test('split suggestions retain the chosen serial rule without mutating the draft',()=>{
  const plan={...blank(),split:{serialRule:'DOC_NO',field:'客户'}}
  const updated=applyProposal(plan,{split:{field:'项目'}})
  assert.equal(updated.split.serialRule,'DOC_NO')
  assert.equal(plan.split.field,'客户')
  assert.equal(author({createdByName:'设计者',createdAt:new Date(2026,9,9,8,3),visibility:'PRIVATE'}),'设计者 · 2026-10-09 08:03 · 仅自己')
})
test('settings updates, deletion and logout use a fresh CSRF header and the correct method',async t=>{
  const calls=[]
  t.mock.method(globalThis,'fetch',async(path,options)=>{
    calls.push([path,options])
    return Response.json(path==='/api/csrf'?{headerName:'X-CSRF-TOKEN',token:'test'}:{})
  })
  await api.saveSetting('models',{id:2,name:'Test'})
  await api.removeSetting('serials',3)
  await api.logout()
  assert.deepEqual(calls.map(([path,opts])=>[path,opts.method]),[
    ['/api/csrf','GET'],['/api/models/2','PUT'],['/api/csrf','GET'],['/api/serials/3','DELETE'],['/api/csrf','GET'],['/logout','POST']
  ])
  assert.equal(calls[1][1].headers.get('Content-Type'),'application/json')
  for(const i of [1,3,5])assert.equal(calls[i][1].headers.get('X-CSRF-TOKEN'),'test')
})
