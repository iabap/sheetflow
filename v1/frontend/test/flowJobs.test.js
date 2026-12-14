import test from 'node:test'
import assert from 'node:assert/strict'
import {sourceProblem,arrange,importPlan} from '../src/flowImport.js'
import {activeJob,percent,pollWhile,downloadUrl} from '../src/flowJobs.js'

test('source validators accept Excel and CSV up to the inclusive batch limits',()=>{
  const file=(ext,size=1)=>({name:'输入.'+ext,size})
  const mb=1024*1024
  const files=[file('XlSx'),file('XLS'),file('csv')]
  assert.equal(sourceProblem(files),'')
  const rows=files.map((file,i)=>({file,enabled:true,sheet:'Sheet1',index:0,header:1,fields:['编号']}))
  arrange(rows,true)
  assert.equal(importPlan(rows).plan.sources[0].name,'输入')
  assert.equal(sourceProblem([file('csv',50*mb),file('xls',50*mb)]),'')
  assert.equal(sourceProblem(Array(64).fill(file('csv'))),'')
  for(const invalid of [[file('xlsm')],[file('csv',0)],[file('csv',50*mb+1)],Array(65).fill(file('xls')),Array(3).fill(file('xlsx',34*mb))])
    assert.ok(sourceProblem(invalid))
})
test('job progress and archived download paths',()=>{
  for(const status of ['QUEUED','RUNNING'])assert.ok(activeJob({status}))
  for(const status of ['FAILED','COMPLETED','CANCELLED'])assert.ok(!activeJob({status}))
  assert.equal(percent({progressTotal:0}),null)
  assert.equal(percent({progressTotal:50,progressDone:12}),24)
  assert.equal(downloadUrl({runId:'abc'}),'/api/flows/runs/abc/download')
})
test('polling stops after completion and suppresses late responses on unmount',async()=>{
  const states=['RUNNING','COMPLETED'],seen=[]
  await new Promise((resolve,reject)=>{
    pollWhile(async()=>states.shift(),status=>{
      seen.push(status)
      if(!activeJob({status}))resolve()
      return activeJob({status})
    },reject,1)
  })
  await new Promise(resolve=>{
    const stop=pollWhile(async()=>{stop();resolve();return 'late'},v=>seen.push(v),assert.fail,1)
  })
  await new Promise(r=>setTimeout(r,10))
  assert.deepEqual(seen,['RUNNING','COMPLETED'])
})
