import {test} from 'node:test'
import assert from 'node:assert/strict'
import {applyProposal,cumulativeProposal,hasEdits,reviewChanges,newStep,projectedFields} from '../src/flow.js'

const base={
  sources:[{name:'登记'},{name:'费用'}],instructions:'保留编号',
  steps:[newStep('sort','排序','费用'),newStep('sort','旁路','登记')],
  outputs:[{sheet:'主表',input:'排序'},{sheet:'旁表',input:'旁路'}],
  bindings:[{sheet:'甲',cell:'B2',input:'排序'},{sheet:'乙',cell:'B2',input:'旁路'}],
  split:{input:'排序',field:'编号',serialRule:'A'}
}

test('two unapplied edits compose against the original draft with dependency order and unrelated bindings intact',()=>{
  const first=applyProposal(base,{steps:[
    {...base.steps[0],input:'正数'},{...newStep('filter','正数','费用'),fn:'gt',arg:'0',field:'支出'}
  ]})
  assert.deepEqual(first.steps.map(s=>s.name),['正数','排序','旁路'])
  const second={steps:[{...first.steps[0],arg:'30'}],remove:{outputs:['旁表'],bindings:[{sheet:'乙',cell:'B2'}],split:true}}
  const merged=cumulativeProposal(base,first,second)
  const applied=applyProposal(base,merged)
  assert.deepEqual(applied,applyProposal(first,second))
  assert.equal(applied.serialRule,'A')
  assert.equal(applied.bindings.length,1)
  assert.equal(applied.bindings[0].sheet,'甲')
  assert.equal(applied.steps[0].arg,'30')
  assert.equal(reviewChanges(base,merged).removed[0].sheet,'旁表')
  assert.equal(base.steps.length,2)
  assert.equal(base.split.serialRule,'A')
})

test('explicit reorder, deletion-only edits and cancelled intermediate steps',()=>{
  const order={stepOrder:['旁路','排序']}
  assert.ok(hasEdits(order))
  assert.ok(hasEdits({remove:{split:true}}))
  assert.throws(()=>applyProposal(base,{stepOrder:['排序']}),/步骤名称/)
  assert.throws(()=>applyProposal(base,{steps:[{...base.steps[0],input:'排序'}]}),/循环引用/)
  const first=applyProposal(base,{steps:[newStep('sort','临时','费用')]})
  const second={...order,remove:{steps:['临时']}}
  assert.deepEqual(applyProposal(base,cumulativeProposal(base,first,second)),applyProposal(base,order))
})

test('reconciliation exposes the new group at the correct point, without choosing any business fields',()=>{
  const step=newStep('reconcile','匹配','费用','登记')
  assert.deepEqual(step.keys,Array(7).fill(''))
  assert.deepEqual(step.match,Array(3).fill(''))
  assert.equal(step.fn,'matched')
  const fields=projectedFields(base,{费用:['单号','金额'],登记:['客户']},{steps:[{...base.steps[0],input:'匹配'},step]})
  assert.deepEqual(fields.排序,['单号','金额','归属分组'])
})
