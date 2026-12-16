import {test} from 'node:test'
import assert from 'node:assert/strict'
import {noteText,ruleGroups} from '../src/ruleOutline.js'

test('a decision shows its answer and real names but retains the original for editing',()=>{
  const raw='S1 的「编号」有 33 组。每份文件按哪一列生成？ 按「编号」分组，按代码匹配 S2「客户」'
  const note=noteText(raw,['底稿','明细'])
  assert.equal(note.topic,'每份文件按哪一列生成')
  assert.equal(note.text,'按「编号」分组，按代码匹配 「明细」的「客户」')
  assert.equal(note.question+' '+note.answer,raw)
  assert.equal(noteText('对应什么？ P1!A4、XS1、S12、工作表 P2',['底稿'],['表甲','表乙']).text,'P1!A4、XS1、S12、工作表 「表乙」')
  assert.equal(noteText('产品型号是什么？ S1',['底稿']).text,'S1')
  assert.equal(noteText('字段取自哪里？ 取 S1「日期」',['底稿','S1']).text,'取 S1「日期」')
})
test('short answers keep the target and manual notes retain their original wording',()=>{
  const note=noteText('订单页「合计」行的「备注」填什么？ 留空',[],['订单'])
  assert.equal(note.topic,'订单 · 合计 · 备注')
  assert.equal(note.text,'留空')
  const raw='S1 系列仅展示已发货订单'
  assert.equal(noteText(raw,['出库']).text,raw)
  assert.equal(noteText('自定义要求？').text,'自定义要求？')
})
test('rules follow the actual workbook order and keep step positions and binding identity',()=>{
  const items=[{type:'step',name:'有效'},{type:'step',name:'小计'},{type:'binding',name:'乙',cell:'A1'},
    {type:'binding',name:'甲',cell:'B2'},{type:'binding',name:'乙',cell:'A3'}].map(rule=>({rule}))
  const groups=ruleGroups(items,{steps:[{name:'有效',op:'filter'},{name:'小计',op:'subtotal'}],bindings:[
    {sheet:'乙',cell:'A1',field:'部门'},{sheet:'乙',cell:'A3',field:'费用'}]},['甲','乙'])
  assert.deepEqual(groups.map(g=>g.id),['steps','bind:甲','bind:乙'])
  assert.equal(groups[0].hint,'筛选行、多层分组小计')
  assert.equal(groups[0].items[1].position,2)
  assert.equal(groups[2].hint,'部门、费用')
  assert.equal(groups[2].items[1].rule,items[4].rule)
})
