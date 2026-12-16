import {test} from 'node:test'
import assert from 'node:assert/strict'
import {checkDetails,checkGroups,needsTrialReview,referenceText,trialMessage,trialNotes} from '../src/trialReport.js'

const amount={label:'费用',before:'9007199254740993.00000036',after:'9007199254740993.00000036',
  difference:'0',matchedGroups:2,totalGroups:2}
const report={status:'CHECKED',fileCount:2,checks:[amount],warnings:[]}

test('missing, failed and unverifiable trials never imply an amount check succeeded',()=>{
  assert.equal(needsTrialReview(),false)
  assert.match(trialMessage()[0],/还没有试算/)
  const error={status:'ERROR',warnings:['试算未完成，无法核对输出。']}
  assert.ok(needsTrialReview(error))
  assert.match(trialMessage(error)[0],/未完成/)
  assert.deepEqual(trialNotes(error),[])
  const empty={status:'UNVERIFIED',warnings:['模板尚未标注，暂无实际填充结果。']}
  assert.ok(needsTrialReview(empty))
  assert.match(trialMessage(empty)[0],/无法核对/)
  assert.equal(trialNotes(empty)[0][1],empty.warnings[0])
  const ordinary={status:'UNVERIFIED',fileCount:1,checks:[]}
  assert.equal(needsTrialReview(ordinary),false)
  assert.match(trialMessage(ordinary)[0],/暂无可比/)
})

test('only verified matching groups count, including exact decimals and offsetting differences',()=>{
  assert.equal(needsTrialReview(report),false)
  assert.match(trialMessage(report)[0],/1 项汇总数值一致/)
  const opposite={...amount,matchedGroups:0}
  const small={...amount,after:'9007199254740993.00000037',difference:'0.00000001',matchedGroups:1}
  const warning='费用有 1 份文件缺少明细或含小计，未计入比较。'
  const results={...report,checks:[amount,opposite,small],warnings:[
    '费用有 2 组差异。各组正负差额恰好抵消，请逐组核对。','费用有 1 组差异。',warning]}
  assert.equal(needsTrialReview({...results,warnings:[]}),true)
  assert.match(trialMessage(results)[0],/数值有差异/)
  assert.deepEqual(checkGroups(results),{same:[amount],different:[opposite,small]})
  assert.match(checkDetails(opposite),/0 \/ 2 组一致.*抵消/)
  assert.match(checkDetails(small),/0\.00000001/)
  assert.deepEqual(trialNotes(results),[['',warning]])
})

test('file, duplicate and fallback warnings are actionable and each appears once',()=>{
  const r={...report,emptyDetailFiles:3,duplicateRows:122,fallbackGroups:2,fallbackRows:17,warnings:[
    '3 份文件至少有一个明细区没有有效数据。','同一来源行分配到多个组，跨组汇总会重复计算。',
    '有分组未匹配到合同，已按规则使用该客户全部有效流水。']}
  const hints=trialNotes(r)
  assert.match(trialMessage(r)[0],/明细分配/)
  assert.equal(hints.length,3)
  assert.match(hints[0].join(''),/3 份文件.*匹配/)
  assert.match(hints[1].join(''),/122 行.*可保留.*重复计入/)
  assert.match(hints[2].join(''),/2 组.*17 行/)
})

test('reference comparisons and optional assistant reviews remain separate from local results',()=>{
  const mismatched={compared:true,match:false,fileNames:{matched:1,checked:2}}
  assert.match(trialMessage(report,mismatched)[0],/参考成品/)
  assert.equal(needsTrialReview(report,{compared:true,match:true},{issues:[]}),false)
  assert.ok(needsTrialReview(report,null,{incomplete:true}))
  assert.match(trialMessage(report,null,{issues:['比较字段不同']})[0],/规则冲突/)
  assert.equal(referenceText('P2!A10 ← S1 · 取「S1」',['底稿'],['封面','明细']),'明细 A10 ← 底稿 · 取「S1」')
  assert.equal(referenceText('第 2 张表有 3 份小计行数不同。',[],['封面','明细']),'「明细」有 3 份小计行数不同。')
  assert.equal(referenceText('P3!A10 ← S2 · 取「S1」'),'工作表 3 A10 ← 数据源 2 · 取「S1」')
  assert.equal(referenceText('参考成品中 2 个文件名有 0 个能与试算结果一一对应，请核对分组和命名格式。'),'请核对分组和文件命名格式。')
})
