import test from 'node:test'
import assert from 'node:assert/strict'
import {emptyOverrides,mergeFixes,runtimeRules,nextRepair,healSummary,chatMessages,saveChat,readChat} from '../src/flow.js'

test('merge selected runtime rules immutably across diagnoses and reset',()=>{
  const source='订单',empty=emptyOverrides()
  const header=mergeFixes(empty,[{kind:'HEADER',source,header:2}])
  const merged=mergeFixes(header,[{kind:'ALIAS',source,actualField:'客户编码',targetField:'客户编号'},{kind:'CLEAN_NUMBERS'}])
  assert.deepEqual(JSON.parse(JSON.stringify(merged)),{sources:{订单:{header:2,aliases:{客户编码:'客户编号'}}},cleanNumbers:true})
  assert.equal(runtimeRules(merged),'表头第 2 行 · 客户编码→客户编号 · 数值格式清理')
  assert.equal(runtimeRules(header),'表头第 2 行')
  assert.deepEqual(empty,emptyOverrides())
  assert.equal(runtimeRules(emptyOverrides()),'')
  assert.deepEqual(mergeFixes(merged,[]),merged)
})
test('source names are data keys, including built-in property names',()=>{
  const next=mergeFixes(emptyOverrides(),[{kind:'ALIAS',source:'__proto__',actualField:'constructor',targetField:'客户编号'}])
  assert.equal(next.sources.__proto__.aliases.constructor,'客户编号')
  assert.equal({}.aliases,undefined)
})
test('allow at most two retries and stop on success, draft change or close',()=>{
  const history=[]
  for(const attempt of [1,2]){
    const entry=nextRepair(history,'缺少列',false,false)
    assert.deepEqual(entry,{attempt,error:'缺少列'})
    history.push(entry)
    assert.equal(healSummary(history),'已自动修复 '+attempt+' 处试跑问题')
  }
  assert.equal(healSummary(history,true),'已尝试自动修复 2 次')
  assert.equal(nextRepair(history,'失败',false,false),null)
  for(const args of [[null,false,false],['失败',true,false],['失败',false,true]])assert.equal(nextRepair([],...args),null)
})
test('chat strips technical turns and non-message data',()=>{
  const history=[{role:'user',id:'1',content:'汇总',rows:[1]},{role:'tool',content:'tool'},
    {role:'user',repair:true,content:'repair'},{role:'assistant',id:'2',content:'建议'}]
  assert.deepEqual(chatMessages(history),[{role:'user',id:'1',content:'汇总'},{role:'assistant',id:'2',content:'建议'}])
})
test('session restores confirmed rules, clarification and answers only for matching key',t=>{
  const store=new Map()
  Object.defineProperty(globalThis,'sessionStorage',{configurable:true,value:{
    getItem:key=>store.get(key),setItem:(key,value)=>store.set(key,value),removeItem:key=>store.delete(key)}})
  t.after(()=>delete globalThis.sessionStorage)
  const key='flow-chat:DEMO:4'
  const session={modelId:23,messages:[{role:'user',id:'1',content:'汇总'}],understood:['按客户汇总'],
    clarification:{message:'如何汇总',questions:[{id:'q1',question:'口径'}]},answers:{q1:{selected:['求和'],custom:'按月'}}}
  saveChat(key,{...session,workbook:{rows:['private']},proposal:{}})
  assert.deepEqual(readChat(key),session)
  assert.equal(readChat('flow-chat:DEMO:5'),null)
  saveChat(key,null)
  assert.equal(readChat(key),null)
  for(const flag of ['standard','localDesign']){
    store.set(key,JSON.stringify({...session,clarification:{...session.clarification,[flag]:true}}))
    assert.equal(readChat(key),null)
  }
  store.set(key,'{broken')
  assert.equal(readChat(key),null)
  store.set(key,JSON.stringify({...session,answers:{}}))
  assert.equal(readChat(key),null)
})
