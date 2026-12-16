import test from 'node:test'
import assert from 'node:assert/strict'
import {api} from '../src/api.js'
import {assistantError,isFreshImport,referenceProblem,requestHistory,traceLine,traceSummary,trialMessage} from '../src/agentWorkspace.js'

test('long-term instructions keep an imported plan eligible; custom outputs and prior edits do not',()=>{
  const plan={instructions:'',sources:[{name:'来源',header:2}],outputs:[{input:'来源',sheet:'清单',columns:[]}],steps:[],bindings:[]}
  const initial=JSON.stringify(plan)
  assert.equal(isFreshImport(plan,''),false)
  assert.equal(isFreshImport({...plan,instructions:'按部门分别导出'},initial),true)
  for(const edit of [
    {steps:[{op:'sort'}]}, {bindings:[{cell:'A3'}]}, {split:{field:'部门'}},
    {sources:[{name:'资料',header:1}]}, {outputs:[{...plan.outputs[0],sheet:'自定义'}]},
    {outputs:[{...plan.outputs[0],columns:[{field:'部门'}]}]}
  ])assert.equal(isFreshImport({...plan,...edit},initial),false)
  const configured={...plan,steps:[{op:'sort'}]}
  assert.equal(isFreshImport(configured,JSON.stringify(configured)),false)
})

test('replaying a clarification never duplicates questions or a failed response in the committed history',()=>{
  const committed=[{role:'user',content:'只输出“清单”'},{role:'assistant',content:'请确认'}]
  const card={message:'请确认',questions:[{question:'分文件？',options:['是','否']}]}
  for(const failure of ['HTTP 503','停止','试算失败']){
    const attempt=requestHistory(committed,card)
    assert.deepEqual(attempt.map(x=>x.content),['只输出“清单”','请确认\n1. 分文件？ 是 / 否'])
    attempt.push({role:'user',content:'是'},{role:'assistant',content:failure})
  }
  assert.deepEqual(committed.map(x=>x.content),['只输出“清单”','请确认'])
  assert.equal(requestHistory(Array.from({length:20},()=>({role:'user'}))).length,16)
})

test('assistant errors keep HTTP status without leaking response bodies',()=>{
  assert.match(assistantError({status:403}),/工作区/)
  const message=assistantError({status:503,message:'private body'})
  assert.match(message,/助手连接失败.*HTTP 503/)
  assert.doesNotMatch(message,/private body/)
  assert.equal(assistantError({status:400,message:'请补齐文件'}),'请补齐文件')
})

test('reference type and compressed size limits',()=>{
  for(const [name,mb] of [['A.XLSX',20],['a.zip',50]]){
    const size=mb*1024*1024
    assert.equal(referenceProblem({name,size}),'')
    assert.ok(referenceProblem({name,size:size+1}))
  }
  assert.ok(referenceProblem({name:'a.xls',size:1}))
  assert.ok(referenceProblem({name:'a.zip',size:0}))
})
test('trace keeps the status and summary',()=>{
  assert.equal(traceLine({title:'试算',status:'done',summary:'通过'}),'✓ 试算 · 通过')
  assert.equal(traceLine({title:'试算',status:'running'}),'… 试算')
})
test('trial history distinguishes a corrected proposal, retained result and unresolved trial',()=>{
  const done={tool:'test_plan',status:'done'},failed={tool:'test_plan',status:'error'}
  assert.match(traceSummary([failed,done],true),/已自动修正并复核/)
  assert.match(traceSummary([done,failed],true),/沿用已通过的方案/)
  assert.doesNotMatch(traceSummary([failed],false),/修正|通过/)
  assert.doesNotMatch(traceSummary([{tool:'profile_sources',status:'error'},done],true),/已自动修正/)
})
test('workspace upload and deletion use csrf and encoded id',async t=>{
  const calls=[]
  t.mock.method(globalThis,'fetch',async(path,options)=>{
    if(path==='/api/csrf')return Response.json({headerName:'X-CSRF',token:'test'})
    assert.equal(options.headers.get('X-CSRF'),'test')
    calls.push([path,options.method,options.body])
    return options.method==='POST'?Response.json({workspaceId:'a/b'}):new Response(null,{status:204})
  })
  const body=new FormData()
  const {workspaceId}=await api.createAgentWorkspace(body)
  await api.deleteAgentWorkspace(workspaceId)
  assert.deepEqual(calls,[['/api/flows/agent/workspace','POST',body],['/api/flows/agent/workspace/a%2Fb','DELETE',undefined]])
})

test('legacy trial errors and failed trace steps do not show repair instructions',()=>{
  const raw='分文件 · SPLIT_EMPTY: 拆分字段存在空值。不要将其他表的列名加入本表'
  assert.match(trialMessage(raw),/分组列为空/)
  assert.doesNotMatch(traceLine({title:'核对分文件',status:'error',summary:raw}),/SPLIT_|不要将/)
  assert.doesNotMatch(trialMessage('SPLIT_KEYS: 请检查 split.keys'),/split|SPLIT/)
  assert.equal(trialMessage('第 3 步的公式找不到「金额」'),'第 3 步的公式找不到「金额」')
})
