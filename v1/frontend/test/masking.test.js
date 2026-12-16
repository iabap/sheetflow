import {test} from 'node:test'
import assert from 'node:assert/strict'
import {readTerms,previewMask} from '../src/masking.js'

test('hidden terms survive additions, blank lines and exact repeats',()=>{
  const saved=['财务部','AB']
  assert.deepEqual(readTerms(saved,' AB \r\n  ab \r\n财务部\r南区\n\n'),{
    terms:['财务部','AB','ab','南区'],error:''
  })
  assert.deepEqual(saved,['财务部','AB'])
  assert.deepEqual(readTerms([],'   '),{terms:[],error:''})
})

test('personal term limits use characters and reject control characters',()=>{
  const words=Array.from({length:100},(_,i)=>'单位'+i)
  assert.equal(readTerms(words,'单位1').error,'')
  assert.ok(readTerms(words,'单位100').error)
  assert.equal(readTerms([],'🟢'.repeat(100)).error,'')
  for(const word of ['🟢','🟢'.repeat(101),'甲\t乙','甲\u2028乙','甲\0乙'])
    assert.ok(readTerms([],word).error)
})

test('preview uses stable literal replacements, with longest match first',()=>{
  const entries=['华东','华东区','A.*','[1]','\\$']
  assert.deepEqual(previewMask('华东区 华东 华东区 A.* a.* [1] \\$',entries),{
    text:'〔隐藏1〕 〔隐藏2〕 〔隐藏1〕 〔隐藏3〕 a.* 〔隐藏4〕 〔隐藏5〕',count:6
  })
  assert.deepEqual(previewMask('正常',[]),{text:'正常',count:0})
})
