import test from 'node:test'
import assert from 'node:assert/strict'
import {arrange,hasSameStructure,importPlan} from '../src/flowImport.js'
import {applyProposal,normalizeProposal} from '../src/flow.js'
const row=(name,sheet='销售',index=0)=>({file:{name:name+'.xlsx',size:100},sheet,index,enabled:true,header:2,fields:['编号','金额']})
test('a repeated single join key is unambiguous but composite keys must be checked',()=>{
  const step={op:'join',keys:['客户'],match:['编号','编号']}
  const composite={...step,keys:['客户','地区']}
  const result=normalizeProposal({steps:[step,composite]})
  assert.deepEqual(result.steps[0].match,['编号'])
  assert.deepEqual(result.steps[1],composite)
  assert.equal(step.match.length,2)
})
test('merge controls require two enabled sheets with the same nonempty structure',()=>{
  const contracts={...row('导入底稿'),fields:['合同号','合同金额']}
  const ledger={...row('FBL5N客户明细账'),header:1,fields:['客户','凭证编号','总帐金额']}
  assert.equal(hasSameStructure([contracts,ledger]),false)
  const jan=row('一月订单'),feb=row('二月订单')
  feb.fields.reverse()
  assert.equal(hasSameStructure([jan,ledger,feb]),true)
  for(const change of [{enabled:false},{header:1},{fields:['金额']},{index:1}]){
    assert.equal(hasSameStructure([jan,{...feb,...change}]),false)
  }
  assert.equal(hasSameStructure([{...jan,fields:[]},{...feb,fields:[]}]),false)
})
test('first sheets with matching fields can be appended in any column order',()=>{
  const rows=[row('一月'),row('二月','销售2'),row('药品','库存',1)]
  rows[1].fields.reverse()
  arrange(rows,true)
  const {plan,groups}=importPlan(rows)
  assert.equal(plan.sources[0].sheet,'')
  assert.deepEqual(groups.map(g=>g.length),[2,1])
  assert.equal(plan.sources[1].sheet,'库存')
  arrange(rows,false)
  assert.equal(importPlan(rows).groups.length,3)
})
test('invalid grouping and unselected sheets never silently enter the plan',()=>{
  const rows=[row('一月'),row('二月')]
  arrange(rows,true)
  rows[1].fields=['单号']
  assert.throws(()=>importPlan(rows),/分开命名/)
  rows[1].enabled=false
  assert.equal(importPlan(rows).groups[0].length,1)
  rows[0].warning='表头重复'
  assert.throws(()=>importPlan(rows),/表头行/)
})
test('confirmed assistant outputs can replace provisional sheets while preserving the original',()=>{
  const rows=[row('1'),row('2')]
  arrange(rows,false)
  const {plan}=importPlan(rows)
  const next=applyProposal(plan,{outputs:[{sheet:'核对结果',input:'1'}],replaceOutputs:true})
  assert.equal(plan.outputs.length,2)
  assert.deepEqual(next.outputs.map(s=>s.sheet),['核对结果'])
})
test('assistant split configuration survives renames and does not change the original plan',async()=>{
  const {rename}=await import('../src/flow.js')
  const rows=[row('订单'),row('回款')]
  arrange(rows,false)
  const {plan}=importPlan(rows)
  const next=applyProposal(plan,{split:{input:'订单',field:'编号',pattern:'{分组}',keys:{回款:'编码'}}})
  rename(next,'订单','商品订单')
  rename(next,'回款','收款')
  assert.equal(next.split.input,'商品订单')
  assert.deepEqual(next.split.keys,{收款:'编码'})
  assert.equal(plan.split,undefined)
})
test('assistant identifies two original detail rows and checks their inputs independently',async()=>{
  const {detailBands,layoutPrompt,suggestionProblem,resolveBindingSources}=await import('../src/flow.js')
  const line=(i,a='',b='')=>({cells:[a,b].map((text,j)=>({address:'AB'[j]+i,text,across:1,down:1}))})
  const book={sheets:[{name:'明细',widths:[50,50],lines:[line(1,'编号','金额'),line(2),line(3,'编号','合计'),line(4)]}]}
  const prompt=layoutPrompt(book)
  assert.match(prompt,/A2\(编号\)/)
  assert.match(prompt,/A4\(编号\)/)
  const a={sheet:'明细',cell:'A2',input:'订单',field:'编号',mode:'rows'}
  const marks=[a,{...a,cell:'A4'}]
  assert.equal(detailBands(marks).length,2)
  assert.equal(suggestionProblem(book,a,{订单:['编号']},marks,true),'')
  const plan={sources:[],steps:[{op:'calc',input:'订单',name:'加税'}],outputs:[]}
  const proposal={bindings:[a,{...a,cell:'A4',input:'加税'}]}
  assert.deepEqual(resolveBindingSources(plan,{订单:[],加税:[]},proposal).bindings,proposal.bindings)
})
test('assistant resolves a sheet name to its stage and only keeps actual split links',()=>{
  const plan={sources:[{name:'订单'},{name:'回款'}],steps:[],outputs:[{sheet:'订单表',input:'订单'},{sheet:'到账',input:'回款'}]}
  const {split}=normalizeProposal({split:{input:'订单表',field:'客户',keys:{回款:'编码',客户名称:'客户名称'}}},plan)
  assert.deepEqual(split,{input:'订单',field:'客户',pattern:'{序号}_{分组}',keys:{回款:'编码'}})
})
