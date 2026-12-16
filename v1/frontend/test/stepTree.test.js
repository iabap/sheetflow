import test from 'node:test'
import assert from 'node:assert/strict'
import {examples} from '../src/flow.js'
import {stepTree} from '../src/stepTree.js'

test('separate the ledger from contracts, preserving step numbers and both shipment branches',()=>{
  const rows=stepTree(examples.master.plan,'steps',3)
  assert.deepEqual(rows.map(n=>n.number),['','01','02','03','04','05','','06','07','08','09'])
  assert.deepEqual(rows.map(n=>n.depth),[0,0,0,0,1,1,0,0,0,0,0])
  assert.deepEqual(rows.filter(n=>n.fork).map(n=>n.parents[0].name),['计算未开票','计算未开票'])
  assert.deepEqual(rows[4].guides,[0])
  assert.deepEqual(rows[5].guides,[])
  assert.equal(rows[4].active,true)
  assert.deepEqual(rows.filter(n=>n.upstream).map(n=>n.name),['导入底稿','有效底稿','合同汇总','计算未开票'])
  assert.equal(rows[5].upstream,undefined)
  assert.equal(rows[5].downstream,false)
})

test('joins display once after both inputs and highlight both paths, without changing the execution order',()=>{
  const plan=examples.sales.plan
  const rows=stepTree(plan,'steps',2)
  assert.deepEqual(rows.map(n=>n.name),['订单','订单汇总','回款','回款汇总','客户名册','核对回款','补充客户信息','计算未收款'])
  assert.deepEqual(rows[5].inputs,['订单汇总','回款汇总'])
  assert.deepEqual(rows.filter(n=>n.upstream).map(n=>n.name),['订单','订单汇总','回款','回款汇总'])
  assert.deepEqual(rows.filter(n=>n.downstream).map(n=>n.name),['补充客户信息','计算未收款'])
  for(const n of rows)assert.equal(n.name,plan[n.key][n.index].name)
  assert.deepEqual(stepTree(plan,'sources',1).filter(n=>n.downstream).map(n=>n.number),['02','03','04','05'])
})

test('nested branches continue the outer connector until the last child',()=>{
  const plan={sources:[{name:'源'}],steps:[
    {name:'A',input:'源'},{name:'B',input:'源'},{name:'C',input:'A'},
    {name:'D',input:'C'},{name:'E',input:'A'}
  ]}
  const rows=stepTree(plan,'steps',0)
  assert.deepEqual(rows.map(n=>n.number),['','01','03','04','05','02'])
  assert.deepEqual(rows.map(n=>n.guides),[[],[0],[0,1],[0,1],[0],[]])
  assert.deepEqual(rows.map(n=>n.depth),[0,1,2,2,2,1])
  assert.deepEqual(rows.filter(n=>n.downstream).map(n=>n.number),['03','04','05'])
})

test('missing, duplicate and forward inputs remain selectable and never form cycles',()=>{
  const plan={sources:[{name:'甲'}],steps:[
    {name:'提前',input:'晚'},{name:'晚',input:'提前'},
    {name:'合并',op:'append',input:'甲',right:'已删除'},
    {name:'甲',input:'甲'},{name:'匹配',op:'reconcile',input:'甲',right:'晚'},
    {name:'无输入',op:'sort',right:'提前'}
  ]}
  const rows=stepTree(plan)
  assert.equal(rows.length,7)
  assert.deepEqual(rows.filter(n=>n.issue).map(n=>n.name).sort(),['甲','提前','合并','匹配','无输入'].sort())
  assert.equal(rows.find(n=>n.name==='无输入').parents.length,0)
  assert.ok(rows.every(n=>!n.active&&!n.upstream&&!n.downstream))
})
