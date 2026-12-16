import {test} from 'node:test'
import assert from 'node:assert/strict'
import {captureDecision,displayThread,retainedDecisions} from '../src/decisionHistory.js'
import {requestHistory} from '../src/agentWorkspace.js'
import {saveChat,readChat,formatClarificationReply} from '../src/flow.js'

function pair(){
  const card={message:'请先确认。',questions:[
    {id:'x',question:'每份文件按哪一列生成？',options:['按编号分组','按客户分组']},
    {id:'y',question:'明细页「产品 / 名称」保留哪些？',multi:true,options:['材料','商品','耗材']}
  ]}
  const answers={x:{selected:['按编号分组'],custom:''},y:{selected:['商品','材料'],custom:'不含赠品'}}
  const intro={role:'assistant',id:'q',content:card.message}
  const supplement='按名称排序\n保留编号'
  const reply={role:'user',id:'r',content:formatClarificationReply(card.questions,answers)+'\n'+supplement}
  const history=[...requestHistory([intro],card),reply]
  const turn=captureDecision('r',card,answers,supplement)
  return {card,answers,intro,supplement,reply,history,turn}
}

test('submitted cards preserve order and separate selected options, custom text and the one supplement',()=>{
  const {history,turn,answers,supplement}=pair()
  const before=structuredClone(history)
  answers.y.selected.push('耗材')
  const [entry,extra]=displayThread(history,[turn])
  assert.equal(entry.items.length,2)
  assert.deepEqual(entry.items[1],{question:'明细页「产品 / 名称」保留哪些？',selected:['商品','材料'],others:['耗材'],custom:'不含赠品'})
  assert.equal(extra.content,supplement)
  assert.deepEqual(history,before)
})

test('previously saved numbered messages recover their choices without treating ordinary lists as answers',()=>{
  const {history,turn}=pair()
  assert.deepEqual(displayThread(history,[]),displayThread(history,[turn]))
  for(const reply of ['1. 改成按客户分组','1. 文件名：新文件\n2. 备注：留空']){
    const messages=[history[0],{...history[1],content:reply}]
    assert.deepEqual(displayThread(messages,[]),messages)
  }
})

test('an active or failed question set stays editable, including restored retries, with no second copy',()=>{
  const {card,history,turn,reply,intro,supplement}=pair()
  const active={...card,submittedId:'r',supplement}
  assert.deepEqual(displayThread([intro],[],card),[])
  assert.deepEqual(displayThread(history,[turn],active),[{...reply,content:supplement}])
  assert.deepEqual(displayThread([intro,reply],[],active),[{...reply,content:supplement}])
  assert.deepEqual(displayThread(history,[turn],{...active,supplement:''}),[])
  assert.deepEqual(displayThread([...history,intro],[turn],card),displayThread(history,[turn]))
})

test('only submitted choices from this session are stored, without changing model messages',t=>{
  const store=new Map()
  Object.defineProperty(globalThis,'sessionStorage',{configurable:true,value:{
    getItem:k=>store.get(k),setItem:(k,v)=>store.set(k,v),removeItem:k=>store.delete(k)}})
  t.after(()=>delete globalThis.sessionStorage)
  const {turn,history}=pair()
  const session={messages:history,understood:[],answers:{},clarification:null}
  const tricky={id:'r',supplement:'',items:[{question:'问：保留哪些？',selected:['收款 / 付款','A、B'],custom:'含税',others:['未税']}]}
  const decisions=[null,{},tricky,{...turn,id:'stale'}]
  assert.deepEqual(retainedDecisions(decisions,history),[tricky])
  saveChat('chat',{...session,decisions})
  const restored=readChat('chat')
  assert.deepEqual(restored.messages,history)
  assert.deepEqual(restored.decisions,[tricky])
  saveChat('chat',null)
  assert.equal(readChat('chat'),null)
})
