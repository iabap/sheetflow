import {test} from 'node:test'
import assert from 'node:assert/strict'
import {changeSet,executionKey,calculationPlan,effectiveRules,protectedConflict,trialSummary,impact,reviewRoute} from '../src/assistantReview.js'
import {isFreshImport} from '../src/agentWorkspace.js'
import {blank,clone} from '../src/flow.js'

function project(){
  return {sources:[{name:'订单',header:1},{name:'目录',header:1}],steps:[
    {name:'有效订单',op:'filter',input:'订单',field:'数量',fn:'gt',arg:'0',constant:true},
    {name:'产品',op:'dedup',input:'目录',keys:['编号'],fn:'first'},
    {name:'清单',op:'join',input:'有效订单',right:'产品',keys:['编号'],match:['编号'],fn:'manyToOne'}],
    outputs:[{sheet:'报表',input:'清单',columns:[]}],bindings:[{sheet:'汇总',cell:'C3',input:'清单',mode:'sum',field:'数量'}],
    split:{input:'有效订单',field:'客户',keys:{清单:'购货单位'},pattern:'{序号}_{分组}'}}
}
test('the rule list reflects the plan without adding business defaults',()=>{
  const plan=project()
  const rules=effectiveRules(plan)
  assert.equal(rules.length,7)
  assert.match(rules.find(r=>r.name==='清单').text,/产品/)
  assert.match(rules.at(-1).text,/数量.*合计/)
  plan.split.pattern='{分组:02}.xlsx'
  assert.equal(effectiveRules(plan)[1].text,'{分组:02}.xlsx')
  const initial=blank(),withNotes={...initial,assistantRules:{notes:['按仓库出表']}}
  assert.ok(isFreshImport(withNotes,JSON.stringify(initial)))
  assert.deepEqual(calculationPlan(withNotes),initial)
  assert.equal(executionKey({...withNotes,instructions:'test'}),executionKey(initial))
})
test('rename impacts use real group keys even when file order changes',()=>{
  const before=project(),after=clone(before)
  after.split.pattern='{分组:02}'
  const old=trialSummary({files:[{key:'7',name:'001_7.xlsx'},{key:'9',name:'002_9.xlsx'}],
    report:{detailRows:5,checks:[{label:'总计',after:'12345678901234567890.01'}]},workbook:{data:'local only'}})
  const next={files:[{key:'9',name:'09.xlsx'},{key:'7',name:'07.xlsx'}],
    report:{detailRows:5,checks:[{label:'总计',after:'12345678901234567890.02'}]}}
  assert.ok(!('workbook' in old))
  const info=impact(before,after,old,next)
  assert.equal(info.naming,true)
  assert.equal(info.renamed,2)
  assert.equal(info.examples[0].old,'002_9.xlsx')
  assert.equal(info.added+info.removed,0)
  assert.notEqual(info.amounts[0].before,info.amounts[0].after)
  assert.deepEqual(info.totals.map(t=>t.count),[0,0,0])
  assert.equal(impact(before,after,null,next).hasBaseline,false)
  assert.equal(trialSummary({error:'失败'}),null)
  assert.equal(protectedConflict(before,after,[{type:'split'}],{type:'pattern'}),'')
  assert.match(protectedConflict(before,after,[{type:'pattern'}]),/锁定/)
  after.steps[1].fn='last'
  assert.match(protectedConflict(before,after,[],{type:'pattern'}),/产品/)
})
test('locks propagate through joins, group mappings, reordering, deletions and serial numbers',()=>{
  const before=project()
  const locks=[{type:'binding',name:'汇总',cell:'C3'}]
  const conflict=change=>{const next=clone(before);change(next);return protectedConflict(before,next,locks)}
  assert.ok(conflict(p=>p.steps[1].fn='last'))
  assert.ok(conflict(p=>p.sources[1].header++))
  assert.ok(conflict(p=>p.bindings=[]))
  assert.ok(conflict(p=>p.split.keys.清单='单号'))
  assert.ok(conflict(p=>p.split.field='收件人'))
  assert.equal(conflict(p=>p.split.keys.其他='客户'),'')
  assert.equal(conflict(p=>p.outputs=[]),'')
  const next=clone(before)
  next.steps.reverse()
  assert.match(protectedConflict(before,next,[{type:'step',name:'清单'}]),/锁定/)
  assert.ok(changeSet(before,next).some(c=>c.action==='调序'))
  before.bindings[0].mode='serial'
  assert.ok(conflict(p=>p.split.serialRule='new'))
})
test('auto checks only use an explicitly chosen alternative model',()=>{
  const input={primary:2,plan:project(),text:'关联目录和订单'}
  assert.deepEqual(reviewRoute(input),{modelId:2,deep:true,modelReview:false,reason:'多步加工或跨表规则'})
  assert.equal(reviewRoute({...input,mode:'standard',advanced:5}).modelId,2)
  assert.equal(reviewRoute({...input,advanced:5}).modelId,5)
  assert.equal(reviewRoute({...input,advanced:5,text:'更换文件名'}).modelId,2)
  assert.equal(reviewRoute({...input,mode:'deep'}).modelReview,true)
  assert.equal(reviewRoute({...input,text:'继续',reference:true}).deep,true)
})
