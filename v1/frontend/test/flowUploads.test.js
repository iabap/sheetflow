import test from 'node:test'
import assert from 'node:assert/strict'
import {api} from '../src/api.js'
import {trialMemo,transfer} from '../src/flowUploads.js'

const file=()=>new File(['a,b\n1,2'],'明细.csv',{lastModified:1})
function form(files,plan={},code='DEMO'){
  const body=new FormData()
  body.set('code',code)
  body.set('plan',JSON.stringify(plan))
  for(const f of files)body.append('source0',f)
  return body
}
function setup(t,reply){
  const uploads=[],requests=[]
  t.mock.method(globalThis,'fetch',async(path,{body,headers})=>{
    if(path==='/api/csrf')return Response.json({headerName:'X-CSRF',token:'ok'})
    assert.equal(headers.get('X-CSRF'),'ok')
    if(path==='/api/flows/uploads'){
      uploads.push(body.get('file'))
      return Response.json({id:'id'+uploads.length})
    }
    assert.ok([...body.values()].every(v=>typeof v==='string'))
    requests.push([path,JSON.parse(body.get('uploadIds'))])
    return reply?.(requests.length)||Response.json({})
  })
  return {uploads,requests}
}
test('one upload across inspection, trials, AI workspace, save and export, preserving file order',async t=>{
  const {uploads,requests}=setup(t)
  const a=file(),b=file()
  await api.inspectSource('DEMO',a)
  await Promise.all([api.flowTrial(form([b,a])),api.createAgentWorkspace(form([a,b]))])
  await api.flowSave(form([b,a]))
  await api.flowJobCreate(form([a,b]))
  assert.deepEqual(uploads,[a,b])
  assert.deepEqual(requests[0][1],{file:['id1']})
  assert.deepEqual(requests.find(([p])=>p.endsWith('/trial'))[1],{source0:['id2','id1']})
  assert.deepEqual(requests.at(-1)[1],{source0:['id1','id2']})
  await api.runFlowTrial(2,form([a],{},'OTHER'))
  await api.flowRunJobCreate(2,form([a],{},'OTHER'))
  assert.equal(uploads.length,3)
  assert.equal(transfer.value,null)
})
test('only explicit expiry before processing allows a fresh upload and re-submission',async t=>{
  const {uploads,requests}=setup(t,n=>n===1?Response.json({code:'UPLOAD_EXPIRED',missing:['id1']},{status:410}):n===3?Response.json({},{status:502}):null)
  const a=file(),b=file()
  await api.flowJobCreate(form([a,b]))
  assert.equal(uploads.length,3)
  assert.deepEqual(requests[1][1],{source0:['id3','id2']})
  await assert.rejects(api.flowJobCreate(form([a])),{status:502})
  assert.equal(requests.length,3)
  assert.equal(transfer.value,null)
})
test('preview reuse respects files, rules, overrides, split index and serial numbers',async()=>{
  const once=trialMemo(),f=file()
  let calls=0
  const run=async()=>({workbook:{},count:++calls})
  const a=form([f])
  await once(a,run)
  await once(form([f],{instructions:'changed notes'}),run)
  assert.equal(calls,1)
  a.set('previewIndex','1');await once(a,run)
  a.set('overrides','{}');await once(a,run)
  await once(form([f],{steps:[{op:'sort'}]}),run)
  await once(form([file()],{steps:[{op:'sort'}]}),run)
  await once(a,run,{id:1,serialRule:'serial'})
  await once(a,run,{id:1,serialRule:'serial'})
  assert.equal(calls,7)
})

test('finishing a parallel layout restores the pending source progress',async t=>{
  let finish
  const waiting=new Promise(resolve=>{finish=resolve})
  const {requests}=setup(t,n=>n===1?waiting:Response.json({}))
  const source=api.inspectSource('DEMO',file())
  await new Promise(resolve=>setImmediate(resolve))
  const initial=transfer.value
  assert.ok(initial)
  await api.inspectLayout('DEMO',new File(['x'],'layout.xlsx'))
  assert.equal(requests.length,2)
  assert.equal(transfer.value,initial)
  finish(Response.json([]))
  await source
  assert.equal(transfer.value,null)
})

test('draft references skip uploads across reopen and replacement, publication retains real bytes',async t=>{
  const {draftReference,preparePublication}=await import('../src/flowDrafts.js')
  const {uploads,requests}=setup(t)
  const restore=()=>draftReference('DEMO','draft1',{name:'明细.csv',key:'old',size:3})
  const a=restore(),b=file()
  assert.equal(a.size,3)
  await api.flowTrial(form([restore()]))
  await api.createAgentWorkspace(form([a,b]))
  assert.deepEqual(uploads,[b])
  assert.deepEqual(requests[1][1],{source0:['draft:old','id1']})
  const finish=await preparePublication([a],async()=>new File(['abc'],a.name))
  await api.flowSave(form([a]))
  assert.equal(uploads.length,1)
  finish()
  await api.flowTrial(form([a]))
  assert.equal(await uploads.at(-1).text(),'abc')
})
