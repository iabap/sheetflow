import test from 'node:test'
import assert from 'node:assert/strict'
import {pageInfo,formatBytes,diffGroups,diffStatus} from '../src/platform.js'

test('pages use one-based labels and disable boundary navigation',()=>{
  assert.deepEqual(pageInfo(0,0,0),{label:'第 1 / 1 页 · 共 0 条',prev:false,next:false})
  assert.deepEqual(pageInfo(0,3,45),{label:'第 1 / 3 页 · 共 45 条',prev:false,next:true})
  assert.deepEqual(pageInfo(1,3,45),{label:'第 2 / 3 页 · 共 45 条',prev:true,next:true})
  assert.equal(pageInfo(2,3,45).next,false)
})
test('byte labels keep meaningful precision across units',()=>{
  assert.deepEqual([0,1023,1024,1536,2**20,2**30].map(formatBytes),['0 B','1023 B','1 KB','1.5 KB','1 MB','1 GB'])
})
test('version sections preserve direction, show split, layout and Chinese statuses',()=>{
  const diff={sources:[],steps:[{key:'汇总',status:'ADDED'}],outputs:[],bindings:[],layoutChanged:true,
    split:{status:'REMOVED',before:'按编号拆分',after:'不拆分'}}
  const sections=diffGroups(diff)
  assert.deepEqual(sections.map(s=>s.title),['数据源','加工步骤','输出表','模板标注','文件拆分','版式文件'])
  assert.deepEqual(sections.flatMap(s=>s.items.map(item=>diffStatus[item.status])),['新增','移除','修改'])
  assert.equal(sections[4].items[0].beforeSummary,'按编号拆分')
  assert.equal(sections[4].items[0].afterSummary,'不拆分')
  assert.equal(diffGroups({...diff,layoutChanged:false})[5].items.length,0)
})
