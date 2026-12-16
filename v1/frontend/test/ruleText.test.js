import {test} from 'node:test'
import assert from 'node:assert/strict'
import {effectiveRules} from '../src/assistantReview.js'
import {examples,newStep,operations} from '../src/flow.js'
import {ruleText,tableLabel} from '../src/ruleText.js'

function rendered(plan){
  return effectiveRules(plan).map(rule=>ruleText(rule,plan))
}
function explain(step){
  return rendered({steps:[{name:'结果',input:'订单',...step}]})[0]
}

test('generated steps show source and column names without changing the execution plan',()=>{
  const source='S1 · 分组键非空',step='S1 · 条件列 1'
  const plan={sources:[{name:'导入底稿'},{name:'往来明细'}],steps:[
    {name:source,op:'filter',input:'导入底稿',field:'编号',fn:'notEmpty'},
    {name:step,op:'formula',input:source,arg:'IF(LEN(TRIM([发货日期]&""))>0,[应收额],0)',as:'已发货余额'}
  ],split:{input:step,field:'编号',pattern:'{分组:02}_{名称}',keys:{往来明细:'对应编号'}},
  bindings:[{sheet:'汇总',cell:'B10',mode:'sum',input:step,field:'已发货余额'}]}
  const before=JSON.stringify(plan)
  const rules=rendered(plan)
  assert.doesNotMatch(JSON.stringify(rules),/S1|分组键|条件列/)
  const [split,pattern,filter,calc,binding]=rules
  assert.match(split.summary,/导入底稿.*编号.*每组/)
  assert.match(split.details[0],/往来明细.*对应编号.*编号/)
  assert.equal(pattern.summary,'{分组:02}_{名称}.xlsx')
  assert.match(filter.summary,/只保留.*编号.*不为空/)
  assert.match(calc.title,/已发货余额/)
  assert.match(calc.summary,/发货日期.*有值.*应收额.*否则计 0/)
  assert.ok(calc.details.some(item=>item.includes(plan.steps[1].arg)))
  assert.match(binding.summary,/合计.*导入底稿.*已发货余额/)
  assert.equal(JSON.stringify(plan),before)
  assert.equal(tableLabel('S2',plan),'往来明细')
  assert.equal(tableLabel('S1',{sources:[{name:'订单'},{name:'S1'}]}),'S1')
  assert.equal(tableLabel('S1 项目',plan),'S1 项目')
})

test('only known conditional formulas get interpreted, respecting the input column, negation and escaped quotes',()=>{
  const formula=arg=>explain({op:'formula',as:'金额',arg})
  assert.match(formula('IF(LEN(TRIM([日期]&""))=0,[未收],0)').summary,/日期.*为空.*未收/)
  assert.match(formula('IF(EXACT([代码]&"","001"),[数量],0)').summary,/代码.*是.*001.*数量/)
  assert.match(formula('IF(NOT(OR(EXACT([代码]&"","A""B"),EXACT([代码]&"","C"))),[数量],0)').summary,/代码.*不属于.*A"B.*C.*数量/)
  for(const expression of ['IF(OR(EXACT([代码]&"","A"),EXACT([其他列]&"","B")),[数量],0)',
    'IF(LEN(TRIM([日期]&""))>0,[已收],3)','=ROUND([应收]*0.1,2)']){
    const result=formula(expression)
    assert.equal(result.summary,'逐行计算「金额」')
    assert.ok(result.details.some(line=>line.includes(expression)))
  }
})

test('filters, calculations and decisions distinguish fixed values from fields',()=>{
  const filter={op:'filter',fn:'lt',field:'库存',arg:'补货线'}
  assert.match(explain(filter).summary,/库存.*小于「补货线」/)
  assert.match(explain({...filter,arg:'010',constant:true}).summary,/小于“010”/)
  assert.match(explain({...filter,fn:'notIn',constant:true,arg:'A，B,C'}).summary,/不属于.*A.*B.*C/)
  assert.match(explain({...filter,op:'if',as:'补货',yes:'是',no:'否'}).summary,/库存.*补货线.*补货.*是.*否则.*否/)
  assert.match(explain({op:'calc',fn:'sub',field:'应收',arg:'已收',as:'余额'}).summary,/余额.*应收.*减.*已收/)
  assert.match(explain({op:'calc',fn:'coalesce',constant:true,field:'摘要',arg:'补录',as:'备注'}).summary,/摘要.*空.*“补录”/)
})

test('multi-column joins preserve pair order and group metrics explain renames and row counts',()=>{
  const join=explain({op:'join',right:'客户表',keys:['编号','区域'],match:['客户号','片区'],fn:'manyToOne'})
  assert.match(join.summary,/订单.*客户表.*2 个条件/)
  assert.match(join.details.join(' '),/编号.*对应.*客户号.*区域.*对应.*片区.*多对一.*订单.*全部行/)
  const group=explain({op:'group',keys:[],metrics:[{field:'联系人',fn:'first',as:'负责人'},{fn:'count',as:'笔数'}]})
  assert.match(group.summary,/全表.*2 项/)
  assert.match(group.details.join(' '),/联系人.*首个非空值.*负责人.*统计行数.*笔数/)
  const rules=rendered({outputs:[{sheet:'清单',input:'订单',columns:[{field:'名称',as:'商品名'}]}],bindings:[
    {sheet:'单据',cell:'C2',input:'订单',mode:'first',field:'联系人'},
    {sheet:'单据',cell:'C3',input:'订单',mode:'count',field:'联系人'},
    {sheet:'单据',cell:'C4',mode:'serial',field:'BX-'}]})
  assert.match(rules[0].summary,/订单.*名称.*改名为.*商品名/)
  assert.match(rules[1].summary,/第一行.*联系人/)
  assert.doesNotMatch(rules[1].summary,/非空/)
  assert.match(rules[2].summary,/订单.*行数/)
  assert.match(rules[3].summary,/流水号.*BX-/)
})

test('reconciliation warnings follow the actual fallback setting',()=>{
  const step={op:'reconcile',right:'底稿',keys:['客户','合同','科目','类型','凭证','日期','反记账'],
    match:['客户号','合同号','分组列'],field:'金额',arg:'说明',as:'归属',fn:'matched'}
  assert.match(explain(step).details.join(' '),/只保留匹配到合同.*说明.*分组列.*归属/)
  const fallback=explain({...step,fn:'fallback'})
  assert.match(fallback.details[0],/整组.*没有匹配.*全部有效流水.*多组/)
})

test('all sample rules and unfinished editor steps provide displayable text',()=>{
  const drafts=Object.keys(operations).map(op=>newStep(op,operations[op],'表甲','表乙'))
  for(const plan of [...Object.values(examples).map(sample=>sample.plan),{steps:drafts}]){
    for(const {title,summary,details} of rendered(plan)){
      assert.ok(title&&summary&&Array.isArray(details))
      assert.doesNotMatch([title,summary,...details].join(' '),/undefined|null|\[object Object\]/)
    }
  }
})
