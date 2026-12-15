import test from 'node:test'
import assert from 'node:assert/strict'
import {emptyOverrides,excludeGroups,mergeFixes,runtimeRules,evidenceSummary} from '../src/flow.js'

test('split normalization is opt-in and survives subsequent fixes and JSON transport',()=>{
  const empty=emptyOverrides()
  const aligned=mergeFixes(empty,[{kind:'NORMALIZE_KEYS'}])
  assert.equal(runtimeRules(empty),'')
  assert.equal(runtimeRules(aligned),'忽略拆分键前导零与空格')
  const combined=mergeFixes(aligned,[{kind:'CLEAN_NUMBERS'},{kind:'HEADER',source:'数据',header:2}])
  assert.deepEqual(JSON.parse(JSON.stringify(combined)),{
    sources:{数据:{header:2,aliases:{}}},cleanNumbers:true,normalizeKeys:true
  })
  assert.equal(runtimeRules(combined),'表头第 2 行 · 数值格式清理 · 忽略拆分键前导零与空格')
  assert.equal(runtimeRules(emptyOverrides()),'')
})

test('local evidence pills count known categories in a stable order without exposing keys',()=>{
  assert.deepEqual(evidenceSummary(),[])
  const items=['KEY_FORMAT','FILTERED_OUT','ABSENT_IN_SOURCE','FILTERED_OUT','unknown','__proto__']
    .map(category=>({category,key:'private'}))
  assert.deepEqual(evidenceSummary(items),['步骤筛除 2','原表缺失 1','格式差异 1'])
  assert.deepEqual(evidenceSummary([{category:'RECONCILE_DIFF'}]),['金额差额 1'])
})

test('adoption merges exact group keys, keeps other rules and clears without touching the previous run',()=>{
  const start=mergeFixes(emptyOverrides(),[{kind:'CLEAN_NUMBERS'}])
  const first=excludeGroups(start,['0001','1','0001'])
  const merged=excludeGroups(first,['1','X'])
  assert.deepEqual(first.excludeGroups,['0001','1'])
  assert.deepEqual(JSON.parse(JSON.stringify(merged)).excludeGroups,['0001','1','X'])
  assert.equal(runtimeRules(start),'数值格式清理')
  assert.equal(runtimeRules(merged),'数值格式清理 · 已排除 3 个分组')
  assert.deepEqual(mergeFixes(merged,[{kind:'NORMALIZE_KEYS'}]).excludeGroups,merged.excludeGroups)
  assert.equal(runtimeRules(emptyOverrides()),'')
  assert.equal(emptyOverrides().excludeGroups,undefined)
})
