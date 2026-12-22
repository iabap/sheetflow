import test from 'node:test'
import assert from 'node:assert/strict'
import {sourceQueue} from '../src/sourceQueue.js'

const file=(name,size=10)=>new File([new Uint8Array(size)],name+'.csv')
const tick=()=>new Promise(resolve=>setImmediate(resolve))
const sheet=[{sheet:'表',header:1,fields:['金额']}]
test('append while running, per-file progress, retry and selection order',async()=>{
  const requests=[]
  const q=sourceQueue((file,progress)=>new Promise((resolve,reject)=>requests.push({file,progress,resolve,reject})))
  const files=['a','b','c','d','e'].map(n=>file(n))
  assert.equal(q.add(files.slice(0,2)),'')
  assert.equal(q.add(files.slice(2)),'')
  assert.equal(requests.length,3)
  requests[0].progress(28);requests[2].progress(66)
  assert.deepEqual(q.jobs.value.map(j=>j.percent),[28,0,66,undefined,undefined])
  requests[1].reject(Error('bad'))
  await tick()
  assert.equal(requests.length,4)
  q.retry(q.jobs.value[1])
  assert.equal(requests.length,4)
  requests[3].resolve(sheet);requests[2].resolve(sheet)
  await tick()
  assert.equal(requests.length,6)
  assert.equal(requests.filter(r=>r.file===files[1]).length,2)
  for(const i of [5,0,4])requests[i].resolve(sheet)
  await q.idle()
  assert.deepEqual(q.rows.value.map(r=>r.file),files)
  assert.ok(q.rows.value.every(r=>r.name==='a'))
  q.rows.value[0].name='自定义'
  q.removeRow(q.rows.value[2])
  assert.equal(q.jobs.value.length,4)
  assert.equal(q.rows.value[0].name,'自定义')
})
test('queued and failed files count toward aggregate size and file limits',async()=>{
  const q=sourceQueue(async()=>{throw Error('bad')})
  const big={name:'a.xlsx',size:50*1024*1024}
  q.add([big,big])
  assert.match(q.add([file('b')]),/100 MB/)
  await q.idle()
  assert.match(q.add([file('b')]),/100 MB/)
  q.remove(q.jobs.value[0])
  assert.match(q.add(Array(64).fill(file('c'))),/64/)
  assert.equal(q.add([file('d')]),'')
  await q.idle()
})
test('invalid extensions are skipped and a late retry cannot collide with a manual name',async()=>{
  const first=file('same'),second=file('same')
  let failed=false
  const q=sourceQueue(async f=>{
    if(f===first&&!failed){failed=true;throw Error('bad')}
    return f===first?[{...sheet[0],fields:['日期']}]:sheet
  })
  assert.match(q.add([first,new File(['x'],'bad.txt'),second]),/bad.txt/)
  await q.idle()
  assert.equal(q.jobs.value.length,2)
  q.retry(q.jobs.value[0])
  await q.idle()
  assert.deepEqual(q.rows.value.map(r=>r.name),['same 2','same'])
  q.rows.value[0].name='manual'
  q.add([file('manual')])
  await q.idle()
  assert.equal(q.rows.value[0].name,'manual')
  assert.equal(q.rows.value[2].name,'same')
})
