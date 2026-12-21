import test from 'node:test'
import assert from 'node:assert/strict'
import {tagDraftFile,draftFileKey,buildRetainManifest,appendDraftFiles,tagSavedFiles,readActiveDraft,
  activeDraftCode,setActiveDraft,clearActiveDraft,draftChat,meaningfulDraft,formatDraftTime,draftSummaryText} from '../src/flowDrafts.js'
import {withUploads} from '../src/flowUploads.js'

const book=()=>new File(['contents'],'相同名称.xlsx')
test('retain by draft and object identity, preserving interleaved source order',async()=>{
  const held=tagDraftFile(book(),'a','old'),fresh=book(),other=tagDraftFile(book(),'b','other')
  const files={sources:[[fresh,held],[],[other]],layout:tagDraftFile(book(),'a','layout'),reference:book()}
  assert.equal(draftFileKey(held,'b'),null)
  const manifest={sources:[[null,'old'],[],[null]],layout:'layout',reference:null}
  assert.deepEqual(buildRetainManifest(files,'a'),manifest)
  const body=new FormData()
  body.set('code','DEMO')
  appendDraftFiles(body,files,'a')
  assert.equal(body.get('layout'),null)
  assert.deepEqual(body.getAll('source0'),[fresh])
  const sent=await withUploads('/api/flows/drafts/a',body,async data=>({id:data.get('kind')}),async data=>data)
  assert.deepEqual(JSON.parse(sent.get('retainFiles')),manifest)
  assert.deepEqual(JSON.parse(sent.get('uploadIds')),{source0:['source'],source2:['source'],reference:['reference']})
  tagSavedFiles(files,{id:'a',files:{sources:[[{key:'new'},{key:'old'}],[],[{key:'copy'}]],layout:{key:'layout'},reference:{key:'ref'}}})
  const next=new FormData()
  appendDraftFiles(next,files,'a')
  assert.deepEqual([...next.keys()],['retainFiles'])
  assert.deepEqual(JSON.parse(next.get('retainFiles')),{sources:[['new','old'],[],['copy']],layout:'layout',reference:'ref'})
})
test('active draft is scoped to user and subject and cannot erase another tab’s selection',t=>{
  let data
  const old=Object.getOwnPropertyDescriptor(globalThis,'localStorage')
  Object.defineProperty(globalThis,'localStorage',{configurable:true,value:{
    getItem:()=>data,setItem:(key,s)=>{assert.equal(key,'sheetflow:activeDraft');data=s},removeItem:()=>{data=null}}})
  t.after(()=>{if(old)Object.defineProperty(globalThis,'localStorage',old);else delete globalThis.localStorage})
  setActiveDraft('owner','A','1')
  assert.equal(activeDraftCode('owner'),'A')
  assert.equal(readActiveDraft('owner','A'),'1')
  assert.equal(readActiveDraft('owner','B'),null)
  assert.equal(readActiveDraft('other','A'),null)
  clearActiveDraft('owner','A','2')
  assert.equal(readActiveDraft('owner','A'),'1')
  clearActiveDraft('owner','A','1')
  assert.equal(data,null)
  data='broken'
  assert.equal(readActiveDraft('owner','A'),null)
  Object.defineProperty(globalThis,'localStorage',{configurable:true,get(){throw Error('denied')}})
  setActiveDraft('owner','A','1')
  assert.equal(readActiveDraft('owner','A'),null)
  clearActiveDraft('owner','A','1')
})
test('empty blank and title-only edits wait for manual save',()=>{
  const blank={plan:{steps:[]},choice:'blank',title:'草稿',assistant:true}
  assert.equal(meaningfulDraft(blank),false)
  for(const extra of [{choice:'import'},{plan:{steps:[{}]}},{plan:{bindings:[{}]}},{reference:book()},{fileCount:1},{layout:book()}])
    assert.equal(meaningfulDraft({...blank,...extra}),true)
})
test('ui, conversation and pending proposal survive serialization',()=>{
  const ui={section:'steps',index:1,layoutOpen:false,assistant:true,view:'graph'}
  const chat={messages:[],understood:['按客户汇总'],modelId:4,answers:{},decisions:[],clarification:{questions:[]}}
  const pending={proposal:{steps:[{name:'汇总'}]}}
  assert.deepEqual(JSON.parse(draftChat(ui,chat,pending)),{ui,chat,pending})
})
test('draft list metadata and time are readable',()=>{
  const d=new Date(2026,0,3,9,5)
  assert.equal(formatDraftTime(d.toISOString()),'2026-01-03 09:05')
  assert.equal(formatDraftTime(d,true),'09:05')
  assert.equal(formatDraftTime('bad'),'')
  assert.equal(draftSummaryText({sourceNames:['订单','收款'],fileCount:3,stepCount:2,hasLayout:true,hasReference:true}),
    '订单、收款 · 3 份源文件 · 2 步 · 自定义版式 · 有参考成品')
})
