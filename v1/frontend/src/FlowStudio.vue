<script setup>
import {hashRoute} from './platform.js'
import {activeDraftCode,readActiveDraft,setActiveDraft,clearActiveDraft,appendDraftFiles,tagSavedFiles,
  draftReference,downloadFile,preparePublication,draftChat,formatDraftTime,meaningfulDraft} from './flowDrafts.js'
import FlowTransfer from './FlowTransfer.vue'
import {trialMemo} from './flowUploads.js'
const previewOnce=trialMemo()
import FlowJob from './FlowJob.vue'
import {useFlowJob} from './flowJobs.js'
import {isFreshImport} from './agentWorkspace.js'
import {sourceProblem} from './flowImport.js'
import FlowIcon from './FlowIcon.vue'
import {calculationPlan,executionKey,trialSummary,changeSet} from './assistantReview.js'
import {computed,nextTick,provide,inject,onBeforeUnmount,onMounted,ref,shallowRef,watch} from 'vue'
import {api} from './api.js'
import {useApiActions} from './useApiActions.js'
import {readChat,saveChat,operations,sections,examples,clone,source,output,blank,newStep,applyProposal,description,rename,emptyFilterError} from './flow.js'
import FlowLayout from './FlowLayout.vue'
import FlowEditor from './FlowEditor.vue'
import FlowStart from './FlowStart.vue'
import FlowGraph from './FlowGraph.vue'
import StepTree from './StepTree.vue'
import StepResult from './StepResult.vue'
import DesignStages from './DesignStages.vue'
import TracePreview from './TracePreview.vue'
import {traceIndex,destinations} from './flowTrace.js'
import SerialPicker from './SerialPicker.vue'
import FlowDelivery from './FlowDelivery.vue'
import AssistantDivider from './AssistantDivider.vue'
import {defaultAssistantWidth} from './assistantPane.js'
import FlowCopilot from './FlowCopilot.vue'
const assistantWidth=ref(defaultAssistantWidth)
const handoff=inject('flowHandoff')
const visibility=ref('SHARED'),initialVisibility=ref('SHARED'),rules=ref([])
const notes=ref(''),initialNotes=ref(''),changeNote=ref('')
const saveModal=ref(null),beforeSave=ref(null)
const props=defineProps({grants:Object})
provide('isAdmin',computed(()=>props.grants.isAdmin))
const emit=defineEmits(['dirty','unauthorized'])
const {busy,error,run}=useApiActions(emit)
const {job,exporting,submit,cancel}=useFlowJob(emit,error)
const codes=ref([]),code=ref(''),saved=ref([]),choice=ref('home'),session=ref(0)
const home=computed(()=>choice.value==='home')
const starting=ref(false),seed=ref(''),fileVersion=ref(0),initialPlan=ref('')
const title=ref(''),baseName=ref(''),revision=ref(0),base=ref(''),notice=ref('')
const plan=ref(blank()),groups=ref([]),section=ref('sources'),index=ref(0),assistant=ref(false)
const appliedReview=shallowRef(null)
const current=shallowRef(null),baseline=shallowRef(null),undo=shallowRef(null)
const editorOpen=ref(true),treeOpen=ref(false),focus=ref(null),originCell=shallowRef(null)
const proposed=shallowRef(null)
const traces=computed(()=>traceIndex(current.value?.workbook))
const view=ref('edit'),deliveryOpen=ref(false)
function openLayout(){
  view.value='edit';layoutOpen.value=true;treeOpen.value=false
}
async function editLayout(){
  openLayout()
  await nextTick()
  layoutEditor.value?.showBindings()
}
async function finalPreview(){
  if(awaitingProposal.value)return
  if(!current.value?.workbook)await trial()
  if(current.value?.workbook){view.value='final';layoutOpen.value=false}
  else if(layout.value&&!current.value?.error)openLayout()
}
function downloadTemplate(){downloadFile(layout.value.file)}
const layout=shallowRef(null),layoutOpen=ref(false),layoutInput=ref(null),layoutChanged=ref(false),requestId=ref(0)
const snapshot=computed(()=>JSON.stringify(plan.value))
const calculation=computed(()=>JSON.stringify(calculationPlan(plan.value)))
const drafts=ref([]),draftId=ref(null),draftSavedAt=ref(null),draftSaving=ref(false),draftSynced=ref(true)
const notesOrigin=ref('empty'),notesModel=ref(''),notesPlanKey=ref(''),summarizing=ref(false)
const chatModelId=ref(null),pendingChat=shallowRef(null)
const username=props.grants.user.username
let draftTimer,draftRequest,editVersion=0,summaryVersion=0,pendingSummaryKey='',disposed=false
let demoFileVersion=0,lastChatState=''
const currentPlanKey=()=>executionKey(plan.value)+'|'+(layout.value?.file?.name||'')
function stopSummary(){
  summaryVersion++;summarizing.value=false;pendingSummaryKey=''
}
async function summarizeTemplate(force=false){
  const key=currentPlanKey()
  if(!force&&(notesOrigin.value==='manual'&&notes.value.trim()||summarizing.value&&pendingSummaryKey===key))return
  const version=++summaryVersion
  pendingSummaryKey=key;summarizing.value=true
  try{
    const result=await api.summarizeFlow({code:code.value,plan:snapshot.value,modelId:chatModelId.value,
      layoutSheets:layout.value?.book?.sheets?.map(s=>s.name)||[]})
    if(version!==summaryVersion||key!==currentPlanKey())return
    notes.value=result.summary
    notesOrigin.value='ai';notesModel.value=result.aiUsed?result.modelName:'';notesPlanKey.value=key
  }catch(e){
    if(version!==summaryVersion)return
    if(e.status===401)emit('unauthorized',e.message)
    else error.value='简介生成失败，可手动填写或重新总结。'
  }finally{if(version===summaryVersion)stopSummary()}
}
function editNotes(){
  stopSummary();notesOrigin.value='manual';notesModel.value=''
}
function resetDraft(){
  clearTimeout(draftTimer);stopSummary()
  draftId.value=null;draftSavedAt.value=null;draftSynced.value=true
  chatModelId.value=null;pendingChat.value=null;lastChatState=''
  notesOrigin.value='empty';notesModel.value='';notesPlanKey.value=''
}
function shouldSaveDraft(){
  if(home.value||disposed||['init','open','save'].includes(busy.value))return false
  if(!draftId.value&&examples[choice.value]&&!templateDirty.value&&fileVersion.value===demoFileVersion&&!referenceFile.value)return false
  return meaningfulDraft({fileCount:totalFiles.value,layout:layout.value,reference:referenceFile.value,
    plan:plan.value,choice:choice.value,assistant:assistant.value})
}
function draftChanged(immediate=false){
  if(home.value||disposed||['init','open','save'].includes(busy.value))return
  draftSynced.value=false;editVersion++
  clearTimeout(draftTimer)
  if(shouldSaveDraft())draftTimer=setTimeout(saveDraft,immediate?0:1200)
}
function chatChanged(state,immediate=false){
  chatModelId.value=state.modelId||null
  const serialized=JSON.stringify([readChat(chatKey.value),state])
  if(lastChatState===serialized)return
  lastChatState=serialized;pendingChat.value=state
  draftChanged(immediate)
}
function saveDraft(){
  clearTimeout(draftTimer)
  if(home.value||disposed||busy.value==='save')return
  if(draftRequest)return draftRequest.then(()=>{if(!draftSynced.value&&shouldSaveDraft())return saveDraft()})
  if(error.value.startsWith('草稿保存失败。'))error.value=''
  const version=editVersion
  const files={sources:groups.value.map(group=>group.slice()),layout:layout.value?.file,reference:referenceFile.value}
  const ui={section:section.value,index:index.value,view:view.value,layoutOpen:layoutOpen.value,assistant:assistant.value,
    inspection:view.value==='inspect'?inspection.value:null,layoutChanged:layoutChanged.value,freshImport:freshImport.value,
    notesOrigin:notesOrigin.value,notesModel:notesModel.value,modelId:chatModelId.value,
    summaryCurrent:notesPlanKey.value===currentPlanKey(),previewIndex:current.value?.index||0}
  const body=new FormData()
  const metadata={code:code.value,title:title.value,baseRevision:revision.value,choice:choice.value,
    description:notes.value,visibility:visibility.value,plan:snapshot.value,assistantOpen:assistant.value,
    chat:draftChat(ui,readChat(chatKey.value),pendingChat.value)}
  for(const [name,value] of Object.entries(metadata))body.set(name,value)
  const template=saved.value[choice.value]
  if(template)body.set('baseTemplateId',template.id)
  appendDraftFiles(body,files,draftId.value)
  draftSaving.value=true
  draftRequest=api.saveFlowDraft(body,draftId.value).then(result=>{
    tagSavedFiles(files,result)
    draftId.value=result.id;draftSavedAt.value=result.updatedAt
    draftSynced.value=editVersion===version
    setActiveDraft(username,metadata.code,result.id)
    const planAtSave=JSON.parse(metadata.plan)
    const item={...metadata,id:result.id,updatedAt:result.updatedAt,sourceNames:planAtSave.sources.map(s=>s.name),
      fileCount:files.sources.flat().length,stepCount:planAtSave.steps.length,hasLayout:!!files.layout,hasReference:!!files.reference}
    delete item.plan;delete item.chat
    drafts.value=[item,...drafts.value.filter(d=>d.id!==item.id)]
  }).catch(e=>{
    draftSynced.value=false
    if(e.status===401)emit('unauthorized',e.message)
    else error.value='草稿保存失败。'+e.message
  }).finally(()=>{draftSaving.value=false;draftRequest=null})
  return draftRequest
}
async function resumeDraft(id){
  const draft=await api.flowDraft(code.value,id)
  const restore=entry=>draftReference(code.value,id,entry)
  const sources=draft.files.sources.map(group=>group.map(restore))
  const file=restore(draft.files.layout),reference=restore(draft.files.reference)
  const original=file?{file,...await api.inspectLayout(code.value,file)}:null
  const i=saved.value.findIndex(t=>t.id===draft.baseTemplateId)
  const record=saved.value[i],ui=draft.chat?.ui||{}
  resetDraft()
  if(!exporting.value)job.value=null
  assistant.value=false;seed.value='';requestId.value=0;session.value++;undo.value=null
  deliveryOpen.value=false;treeOpen.value=false;inspection.value=null;proposed.value=null
  choice.value=record?String(i):draft.baseTemplateId?'import':draft.choice
  title.value=draft.title;revision.value=record?draft.baseRevision:0
  baseName.value=record?.name||examples[choice.value]?.title||'未命名模板'
  base.value=record?JSON.stringify(JSON.parse(record.definition)):choice.value==='import'?'{}':JSON.stringify(examples[choice.value]?.plan||blank())
  initialVisibility.value=record?.visibility||'SHARED';visibility.value=draft.visibility
  initialNotes.value=record?.description||'';notes.value=draft.description
  notesOrigin.value=ui.notesOrigin||(notes.value?'manual':'empty');notesModel.value=ui.notesModel||''
  // External plans can omit optional arrays that the editor needs for adding columns and bindings.
  if(original)draft.plan.bindings??=[]
  for(const out of draft.plan.outputs)out.columns??=[]
  for(const step of draft.plan.steps)if(step.op==='select')step.metrics??=[]
  plan.value=draft.plan;groups.value=sources;layout.value=original;referenceFile.value=reference
  layoutChanged.value=!!ui.layoutChanged||!!record&&record.hasLayout!==!!original
  initialPlan.value=ui.freshImport?snapshot.value:''
  if(ui.summaryCurrent)notesPlanKey.value=currentPlanKey()
  invalidate(true)
  select(['sources','steps','outputs'].includes(ui.section)?ui.section:'sources',ui.index||0)
  layoutOpen.value=!!original&&!!ui.layoutOpen
  view.value=['edit','empty','final','graph'].includes(ui.view)?ui.view:'edit'
  draftId.value=id;draftSavedAt.value=draft.updatedAt;draftSynced.value=true
  setActiveDraft(username,code.value,id)
  saveChat(chatKey.value,draft.chat?.chat||null)
  pendingChat.value=draft.chat?.pending||null
  chatModelId.value=pendingChat.value?.modelId||ui.modelId||draft.chat?.chat?.modelId||null
  lastChatState=JSON.stringify([readChat(chatKey.value),pendingChat.value])
  assistant.value=!!draft.assistantOpen
  await nextTick()
  try{
    if(sources.length&&sources.every(group=>group.length))await evaluate(ui.previewIndex||0)
  }finally{
    if(view.value==='final'&&!current.value?.workbook)view.value='edit'
    await nextTick()
    if(ui.view==='inspect'&&ui.inspection){
      inspection.value=ui.inspection;view.value='inspect'
      await nextTick()
    }
  }
}
function deleteDraft(id){
  if(!confirm('永久删除这份草稿及其文件？'))return
  run('delete',async()=>{
    await api.deleteFlowDraft(code.value,id)
    drafts.value=drafts.value.filter(d=>d.id!==id)
    clearActiveDraft(username,code.value,id)
  })
}
onBeforeUnmount(()=>{disposed=true;clearTimeout(draftTimer);stopSummary()})
const templateDirty=computed(()=>!!base.value&&(visibility.value!==initialVisibility.value||notes.value!==initialNotes.value||layoutChanged.value||snapshot.value!==base.value||title.value!==baseName.value))
const dirty=computed(()=>home.value?starting.value:templateDirty.value&&!draftSynced.value)
const item=computed(()=>plan.value[section.value][index.value])
const tables=computed(()=>[...plan.value.sources,...plan.value.steps.slice(0,section.value==='steps'?index.value:undefined)].map(t=>t.name))
const resultFor=(result,key,i)=>key==='outputs'?result?.outputs[i]:result?.stages.find(s=>s.name===plan.value[key][i]?.name)
const selected=computed(()=>resultFor(current.value,section.value,index.value))
const prior=computed(()=>resultFor(baseline.value,section.value,index.value))
const fields=shallowRef({}),fieldEnums=shallowRef({})
const totalFiles=computed(()=>groups.value.flat().length)
const freshImport=computed(()=>choice.value==='import'&&!revision.value&&isFreshImport(plan.value,initialPlan.value))
const awaitingProposal=computed(()=>freshImport.value&&assistant.value&&!!requestId.value)
const isReady=computed(()=>!awaitingProposal.value&&!!current.value&&!current.value.error&&(!layout.value||!!current.value.workbook))
const isUpgrade=computed(()=>revision.value>0&&title.value===baseName.value)
const readOnly=computed(()=>isUpgrade.value&&!saved.value[choice.value]?.canEdit)
const scopeLocked=computed(()=>isUpgrade.value&&!saved.value[choice.value]?.canManage)
watch(scopeLocked,locked=>{if(locked)visibility.value=initialVisibility.value})
const historical=computed(()=>isUpgrade.value&&saved.value.some(t=>t.name===baseName.value&&t.revision>revision.value))
const canSave=computed(()=>!readOnly.value&&!historical.value&&!busy.value&&isReady.value&&(!isUpgrade.value||templateDirty.value))
const savedTitle=computed(()=>{
  const version=isUpgrade.value?'v'+revision.value:'新模板'
  if(draftSaving.value)return version+' · 保存中…'
  if(draftSynced.value&&draftId.value)return '草稿已保存 '+formatDraftTime(draftSavedAt.value,true)
  return version+(!draftSynced.value&&(draftId.value||templateDirty.value||totalFiles.value)?' · 未保存':'')
})
watch(dirty,v=>emit('dirty',v))
watch(()=>executionKey(plan.value),()=>invalidate(),{flush:'sync'})
function invalidate(reset=false){
  appliedReview.value=null
  if(reset){baseline.value=null;fields.value={};fieldEnums.value={};fileVersion.value++}
  else if(current.value&&!current.value.error)baseline.value=current.value
  current.value=null;focus.value=null;originCell.value=null;notice.value='';error.value=''
}
const editing=computed(()=>view.value==='edit'&&!layoutOpen.value)
const activePhase=computed(()=>{
  if(home.value)return 'sources'
  if(view.value==='final')return 'final'
  if(view.value==='graph'||view.value==='empty'||layout.value&&editing.value&&section.value==='outputs')return 'steps'
  if(view.value==='inspect')return inspection.value?.type==='step'?'steps':'outputs'
  return layoutOpen.value?'outputs':section.value
})
function select(key,i){
  view.value='edit';layoutOpen.value=false;section.value=key;index.value=i
  treeOpen.value=false;focus.value=null;originCell.value=null
  editorOpen.value=key!=='steps'||!selected.value
}
function stageView(key){
  treeOpen.value=false
  if(key==='final')return finalPreview()
  if(key==='outputs'&&layout.value)return editLayout()
  if(key==='steps'&&!plan.value.steps.length){view.value='empty';layoutOpen.value=false;return}
  const missing=key==='sources'?groups.value.findIndex(g=>!g.length):-1
  select(key,missing>=0?missing:section.value===key&&item.value?index.value:0)
}
function addFromTree(key,op){
  const input=editing.value&&section.value!=='outputs'?item.value?.name:null
  add(key,op,input)
}
function follow(name,row=-1,field='',fromCell=originCell.value){
  const key=plan.value.sources.some(s=>s.name===name)?'sources':'steps'
  const i=plan.value[key].findIndex(s=>s.name===name)
  if(i<0)return
  select(key,i)
  originCell.value=fromCell
  focus.value={row,field:selected.value?.fields.includes(field)?field:''}
  if(selected.value)editorOpen.value=false
  nextTick(()=>document.querySelector('.step-canvas .edit-top')?.scrollIntoView({block:'nearest'}))
}
async function showCell(target){
  if(awaitingProposal.value)return
  let t=target
  if(target.index!=null){
    await run('preview',()=>evaluate(target.index))
    if(current.value?.index!==target.index||error.value)return
    t=destinations(traces.value,target.input,target.row,target.field)[0]
    if(!t){
      notice.value='已切换到对应文件，这一行没有可定位的成品单元格。'
      return
    }
  }
  originCell.value={target:{sheet:t.sheet,cell:t.address},trace:t}
  await finalPreview()
}
function annotate(){
  seed.value=''
  assistant.value=true
  requestId.value++
}
function bind(binding){
  const list=plan.value.bindings.filter(b=>b.sheet!==binding.sheet||b.cell!==binding.cell)
  plan.value.bindings=[...list,binding]
}
function detach(){
  if(!confirm('移除当前 Excel 版式及其标注，保留加工步骤和数据表输出？'))return
  saveChat(chatKey.value,null)
  layout.value=null;layoutChanged.value=true;layoutOpen.value=false;undo.value=null
  requestId.value=0;session.value++
  delete plan.value.bindings
  trial()
}
function upload(file){
  if(!file)return
  if(layout.value&&!confirm('更换版式会清空当前单元格标注，继续吗？'))return
  return run('upload',async()=>{
    if(!file.size||file.size>5242880||!/[.]xlsx$/i.test(file.name))throw Error('请选择不超过 5 MB 的非空 .xlsx 模板')
    const inspected=await api.inspectLayout(code.value,file)
    const fresh=freshImport.value
    // Positions and pending source choices are only meaningful for the inspected layout.
    saveChat(chatKey.value,null)
    layout.value={file,...inspected}
    requestId.value=0;session.value++;undo.value=null;layoutChanged.value=true
    plan.value.bindings=[];openLayout()
    if(fresh)initialPlan.value=snapshot.value
    if(groups.value.every(a=>a.length))await evaluate()
  })
}
function form(definition=snapshot.value){
  const body=new FormData()
  body.set('code',code.value);body.set('plan',definition)
  body.set('name',title.value||'未命名模板')
  if(!templateDirty.value&&revision.value&&saved.value[choice.value])body.set('templateId',saved.value[choice.value].id)
  if(layout.value)body.set('layout',layout.value.file)
  groups.value.forEach((files,i)=>files.forEach(file=>body.append('source'+i,file)))
  return body
}
async function previewProposal(changes){
  const next=applyProposal(plan.value,changes)
  const res=await previewOnce(form(JSON.stringify(next)),api.flowTrial)
  const zeroError=!res.error?emptyFilterError(next,res.stages):''
  return {trial:trialSummary(res),error:res.error||zeroError||null,availableColumns:Object.fromEntries(res.stages.map(s=>[s.name,s.fields])),outputs:res.outputs.map(o=>({
    sheet:o.name,rows:o.count,before:current.value?.outputs.find(v=>v.name===o.name)?.count
  })),workbook:res.workbook,filled:!!layout.value&&!!res.workbook,files:res.files?.length}
}
const chatKeyFor=id=>'flow-chat:'+JSON.stringify([props.grants.user.username,code.value,id])
const chatKey=computed(()=>chatKeyFor(saved.value[choice.value]?.id||choice.value))
function forgetChat(){
  assistant.value=false
  saveChat(chatKey.value,null)
  history.replaceState({...history.state,flowChat:null},'')
}
watch([assistant,chatKey],()=>{
  // Navigation fallback for sessions without a saved draft.
  const flowChat=assistant.value&&!home.value?{code:code.value,id:saved.value[choice.value]?.id,choice:choice.value,
    user:props.grants.user.username,sources:choice.value==='import'?clone(plan.value.sources):undefined}:null
  history.replaceState({...history.state,flowChat},'')
})
const referenceFile=shallowRef(null),workspace=ref(null)
watch([snapshot,title,visibility,notes,groups,layout,referenceFile,assistant,section,index,view,layoutOpen,()=>current.value?.index],
  ()=>draftChanged(),{deep:true})
watch([calculation,groups,layout,referenceFile],()=>{pendingChat.value=null;lastChatState=''},{deep:true,flush:'sync'})
let generation=0
function clearWorkspace(){
  generation++
  if(workspace.value)api.deleteAgentWorkspace(workspace.value.id).catch(()=>{})
  workspace.value=null
}
watch([code,groups,layout,referenceFile,calculation],clearWorkspace,{deep:true,flush:'sync'})
onBeforeUnmount(clearWorkspace)
function forgetWorkspace(id){
  // A restarted server or another tab can retire a cached workspace early.
  // Never retry an authorization failure or delete a newer session.
  if(id&&workspace.value?.id===id)workspace.value=null
}
async function ensureWorkspace(signal,revisionPlan){
  if(!totalFiles.value)return undefined
  const definition=revisionPlan?JSON.stringify(calculationPlan(revisionPlan)):calculation.value
  if(workspace.value?.definition===definition&&Date.now()-workspace.value.created<25*60_000)return workspace.value.id
  clearWorkspace()
  const key=generation,body=form(definition)
  if(referenceFile.value)body.set('reference',referenceFile.value)
  const {workspaceId:id,referenceFiles}=await api.createAgentWorkspace(body)
  if(key!==generation||signal?.aborted){
    api.deleteAgentWorkspace(id).catch(()=>{})
    throw Error('草稿已更改')
  }
  workspace.value={id,key,referenceFiles,definition,created:Date.now()}
  return id
}
const layoutEditor=ref(null),inspection=ref(null)
async function locate(rule){
  if(busy.value)return
  treeOpen.value=false
  if(rule.type==='binding'&&layout.value){
    openLayout()
    await nextTick()
    layoutEditor.value?.locate({sheet:rule.name,cell:rule.cell})
    return
  }
  const key={step:'steps',output:'outputs',source:'sources'}[rule.type]
  if(key){
    const i=plan.value[key].findIndex(s=>(s.name||s.sheet)===rule.name)
    if(i>=0&&!rule.pending)select(key,i)
    else {inspection.value=rule;view.value='inspect'}
  }else if(plan.value.split&&!rule.pending){
    deliveryOpen.value=true
    await nextTick()
    document.querySelector(rule.type==='pattern'?'[aria-label="文件名规则"]':'[aria-label="拆分字段"]')?.focus()
    return
  }else {inspection.value=rule;view.value='inspect'}
  await nextTick()
  document.querySelector('.workspace .canvas')?.scrollIntoView({block:'nearest'})
}
function clearInspection(){if(view.value==='inspect')view.value='edit';inspection.value=null}
watch([calculation,assistant],clearInspection)
watch(referenceFile,()=>{appliedReview.value=null})
const editorMemory=computed(()=>({session:session.value}))
function showReview(review){proposed.value=review}
const review=computed(()=>assistant.value?proposed.value:null)
const changes=computed(()=>review.value?.changes||appliedReview.value?.changes||[])
const previousStep=computed(()=>inspection.value?.type==='step'&&plan.value.steps.find(s=>s.name===inspection.value.name))
const proposedSteps=computed(()=>review.value?.changes.filter(c=>c.type==='step'&&c.action!=='移除')||[])
const context=computed(()=>({code:code.value,memory:editorMemory.value,pendingChat:pendingChat.value,chatModelId:chatModelId.value,chatChanged,locate,clearInspection,showReview,appliedReview:appliedReview.value,current:trialSummary(current.value),ensureWorkspace,forgetWorkspace,referenceFile:referenceFile.value,setReferenceFile:file=>{referenceFile.value=file},chatKey:chatKey.value,seed:seed.value,version:fileVersion.value,fieldEnums:fieldEnums.value,preview:previewProposal,
  imported:freshImport.value,trial,finalPreview,trialError:current.value?.error,hasPreview:!!current.value?.workbook,
  canTrial:!awaitingProposal.value&&!!groups.value.length&&groups.value.every(group=>group.length)}))
function exportResult(){
  run('export',()=>submit(api.flowJobCreate(form())))
}
watch(job,async result=>{
  if(result?.status==='COMPLETED'&&(plan.value.split||plan.value).serialRule){
    notice.value='已导出并分配流水号。再次导出会使用新号码，原文件可从运行记录下载。'
    try{rules.value=await api.serials()}catch(e){error.value=e.message}
  }
})
function exportData(){
  run('export',()=>{
    const body=form(JSON.stringify({...plan.value,bindings:[],serialRule:null}))
    body.delete('layout');body.delete('templateId')
    return submit(api.flowJobCreate(body))
  })
}
function startSplit(){
  const input=(layout.value?plan.value.bindings?.[0]?.input:null)||plan.value.outputs[0]?.input||plan.value.sources[0]?.name
  plan.value.split={input,field:'',keys:{},pattern:(plan.value.serialRule?'{流水号}_':'')+'{序号}_{分组}',serialRule:plan.value.serialRule}
}
function single(){
  deliveryOpen.value=false
  plan.value.serialRule=plan.value.split.serialRule
  delete plan.value.split
  trial()
}
function previewFile(i){
  if(view.value!=='final'&&!layoutOpen.value)select('outputs',0)
  if(layout.value&&!layoutOpen.value)view.value='final'
  run('preview',()=>evaluate(i))
}
async function evaluate(i=0){
  const body=form()
  if(plan.value.split)body.set('previewIndex',i)
  const res=await previewOnce(body,api.flowTrial)
  // A failed split still has usable upstream fields for correcting the key mapping.
  fields.value=Object.fromEntries(res.stages.map(s=>[s.name,s.fields]))
  fieldEnums.value=Object.fromEntries(res.stages.filter(s=>s.enums&&Object.keys(s.enums).length).map(s=>[s.name,s.enums]))
  current.value=res;focus.value=null;originCell.value=null
}
function trial(){return run('trial',evaluate)}
async function load(value){
  resetDraft()
  referenceFile.value=null
  if(!exporting.value)job.value=null
  deliveryOpen.value=false;view.value='edit'
  if(value==='home'){
    choice.value='home';starting.value=false;assistant.value=false;layout.value=null
    groups.value=[];undo.value=null;invalidate(true);session.value++
    return
  }
  const demo=examples[value],record=saved.value[Number(value)]
  const next=demo?clone(demo.plan):record?JSON.parse(record.definition):blank()
  const files=await Promise.all(next.sources.map((_,i)=>Promise.all((demo?.files[i]||[]).map(([key,label])=>api.flowExample(code.value,key,label)))))
  let original=null
  if(record?.hasLayout||demo?.layout){
    const file=demo?.layout?await api.flowExample(code.value,demo.layout,demo.layout):await api.savedLayout(code.value,record.id)
    original={file,...await api.inspectLayout(code.value,file)}
  }
  layout.value=original;layoutChanged.value=false;requestId.value=0
  seed.value='';initialPlan.value='';assistant.value=false
  visibility.value=initialVisibility.value=record?.visibility||'SHARED'
  notes.value=initialNotes.value=record?.description||''
  notesOrigin.value=notes.value?'manual':'empty'
  choice.value=value
  title.value=baseName.value=demo?.title||record?.name||'未命名模板'
  revision.value=record?.revision||0
  plan.value=next;groups.value=files;undo.value=null;session.value++
  base.value=snapshot.value;invalidate(true)
  select(demo?'outputs':'sources',0)
  layoutOpen.value=!!demo?.layout
  if(demo){demoFileVersion=fileVersion.value;await evaluate()}
  if(value==='master'&&current.value?.workbook)await finalPreview()
}
async function open(codeValue){
  const [list,items]=await Promise.all([api.flows(codeValue),api.flowDrafts(codeValue)])
  drafts.value=items
  saved.value=list;code.value=codeValue
  await load('home')
}
function begin({plan:next,groups:files,goal,ai,layout:original,reference,referenceFile:historyFile,sampleTitle}){
  run('import',async()=>{
    resetDraft()
    saveChat(chatKeyFor('import'),null)
    choice.value='import';title.value=baseName.value=sampleTitle||(next.sources.length===1?next.sources[0].name:'合成工作簿')
    revision.value=0;visibility.value=initialVisibility.value='SHARED';notes.value=initialNotes.value=''
    plan.value=next;groups.value=files;layout.value=original;referenceFile.value=historyFile||null
    if(original&&!reference)plan.value.bindings=[]
    layoutChanged.value=false;session.value++;undo.value=null;requestId.value=0
    base.value='{}';initialPlan.value=snapshot.value
    invalidate(true);select('outputs',0);layoutOpen.value=!!original
    seed.value=goal;assistant.value=false
    if(!files.flat().length)return
    // Mount the chat and load models while the source preview runs.
    assistant.value=ai
    await evaluate()
    if(current.value.error){select('sources',Math.min(current.value.stages.length,next.sources.length-1));return}
    if(reference){
      view.value='graph';layoutOpen.value=false
      notice.value='已载入询证函预设规则。请核对助手建议的变更。'
    }
    if(ai&&assistant.value&&(goal||original))requestId.value++
  })
}
onMounted(()=>run('init',async()=>{
  codes.value=props.grants.publishers
  rules.value=await api.serials()
  if(!codes.value.length)throw Error('当前账号没有可用主体')
  const target=handoff.takeStudio()
  const hash=location.hash
  const link=hashRoute(hash)
  if(!target&&link.id==='studio'&&(link.code!==null||link.draft!==null)){
    try{
      const available=codes.value.includes(link.code)
      await open(available?link.code:codes.value[0])
      if(link.code!==null&&!available)throw Error('无法打开这个主体，请确认账号和发布权限。')
      if(link.draft!==null){
        if(!drafts.value.some(d=>d.id===link.draft))throw Error('未找到此草稿，请确认登录账号、主体和草稿链接。')
        await resumeDraft(link.draft)
      }
    }finally{
      if(!disposed&&location.hash===hash)history.replaceState(history.state,'','#studio')
    }
    return
  }
  const resume=!target&&history.state?.flowChat
  const restore=resume&&resume.user===props.grants.user.username&&codes.value.includes(resume.code)
  const activeCode=activeDraftCode(username)
  await open(target?.code||(codes.value.includes(activeCode)?activeCode:restore?resume.code:codes.value[0]))
  const activeId=!target&&readActiveDraft(username,code.value)
  if(activeId&&drafts.value.some(d=>d.id===activeId))return resumeDraft(activeId)
  if(activeId)clearActiveDraft(username,code.value,activeId)
  if(target?.id){
    const i=saved.value.findIndex(t=>t.id===target.id)
    if(i<0)throw Error('未找到该模板版本')
    await load(String(i))
  }else if(restore&&readChat(chatKeyFor(resume.id||resume.choice))){
    const value=resume.id?String(saved.value.findIndex(t=>t.id===resume.id)):resume.choice
    if(value==='-1')return
    await load(value)
    if(value==='import'&&resume.sources?.length){
      plan.value.sources=resume.sources
      plan.value.outputs=resume.sources.map(s=>output(s.name,s.name))
      groups.value=resume.sources.map(()=>[])
      base.value=snapshot.value
      initialPlan.value=snapshot.value
    }
    if(!totalFiles.value)notice.value='对话已恢复。请重新选择本次试算所需的文件。'
    assistant.value=true
  }
}))
function choose(event,isCode=false){
  const value=event.target.value
  event.target.value=isCode?code.value:draftId.value?'draft:'+draftId.value:choice.value
  switchTo(value,isCode)
}
function switchTo(value,isCode=false){
  if(busy.value||draftSaving.value||dirty.value&&!confirm('切换会放弃当前草稿，继续吗？'))return false
  clearTimeout(draftTimer);stopSummary()
  clearActiveDraft(username,code.value,draftId.value)
  forgetChat()
  run('open',()=>isCode?open(value):value.startsWith('draft:')?resumeDraft(value.slice(6)):load(value))
  return true
}
function showHome(){return home.value||switchTo('home')}
defineExpose({showHome})
function openSave(){
  beforeSave.value={title:title.value,notes:notes.value,visibility:visibility.value,
    origin:notesOrigin.value,model:notesModel.value,key:notesPlanKey.value}
  error.value=''
  saveModal.value.showModal()
  if(!notes.value.trim()||notesOrigin.value==='ai'&&notesPlanKey.value!==currentPlanKey())summarizeTemplate()
}
function cancelSave(){
  if(busy.value)return
  stopSummary()
  notesOrigin.value=beforeSave.value.origin;notesModel.value=beforeSave.value.model;notesPlanKey.value=beforeSave.value.key
  title.value=beforeSave.value.title
  notes.value=beforeSave.value.notes
  visibility.value=beforeSave.value.visibility
  changeNote.value=''
  error.value=''
  saveModal.value.close()
  beforeSave.value=null
}
function save(){
  if(summarizing.value||!canSave.value||!title.value.trim()||(isUpgrade.value&&!changeNote.value.trim()))return
  return run('save',async()=>{
    clearTimeout(draftTimer)
    await draftRequest
    const body=form()
    if(draftId.value)body.set('draftId',draftId.value)
    body.set('name',title.value);body.set('base',isUpgrade.value?revision.value:0)
    body.set('changeNote',changeNote.value.trim())
    body.set('visibility',visibility.value);body.set('description',notes.value)
    const finishPublication=await preparePublication([...groups.value.flat(),layout.value?.file,referenceFile.value],api.flowDraftFile)
    const v=await api.flowSave(body)
    finishPublication()
    clearActiveDraft(username,code.value,draftId.value)
    drafts.value=drafts.value.filter(d=>d.id!==draftId.value)
    draftId.value=null;draftSavedAt.value=null;draftSynced.value=true
    initialVisibility.value=visibility.value
    initialNotes.value=notes.value=notes.value.trim()||(isUpgrade.value?initialNotes.value:'')
    changeNote.value=''
    saveModal.value.close()
    beforeSave.value=null
    const previousKey=chatKey.value
    revision.value=v.revision;base.value=snapshot.value;baseName.value=title.value
    layoutChanged.value=false
    const [templates,items]=await Promise.all([api.flows(code.value),api.flowDrafts(code.value)])
    saved.value=templates;drafts.value=items
    choice.value=String(saved.value.findIndex(t=>t.name===title.value&&t.revision===v.revision))
    if(previousKey!==chatKey.value){
      saveChat(chatKey.value,readChat(previousKey))
      saveChat(previousKey,null)
    }
    notice.value=''
  })
}
function unique(prefix){
  const used=[...plan.value.sources,...plan.value.steps,...plan.value.outputs].map(t=>t.name||t.sheet)
  let n=1
  while(used.includes(prefix+' '+n))n++
  return prefix+' '+n
}
function add(key,op,upstream){
  const list=plan.value[key],input=upstream||plan.value.steps.at(-1)?.name||plan.value.sources[0]?.name||''
  if(key==='sources'){list.push(source(unique('数据源')));groups.value.push([])}
  if(key==='steps'){
    list.push(newStep(op,unique(operations[op]),input,plan.value.sources.find(s=>s.name!==input)?.name||''))
    const dest=plan.value.outputs.filter(t=>t.input===input)
    if(dest.length===1)dest[0].input=list.at(-1).name
    else notice.value='要导出这一步的结果，请在输出表中选择它作为输入表。'
  }
  if(key==='outputs')list.push(output(unique('结果'),input))
  if(key==='sources')undo.value=null
  select(key,list.length-1)
}
function remove(){
  if(!confirm('移除此项？引用它的步骤需要重新指定输入。'))return
  if(section.value==='sources'){groups.value.splice(index.value,1);undo.value=null;invalidate(true)}
  const list=plan.value[section.value]
  if(section.value==='steps'){
    for(const out of plan.value.outputs)if(out.input===item.value.name)out.input=item.value.input
  }
  list.splice(index.value,1)
  if(list.length)select(section.value,Math.min(list.length-1,index.value))
  else select('sources',0)
}
function move(d){
  const list=plan.value.steps
  list.splice(index.value+d,0,list.splice(index.value,1)[0])
  select('steps',index.value+d)
}
function changeName(name){
  if(!name||[...plan.value.steps,...plan.value.sources].some(t=>t!==item.value&&t.name===name)){
    error.value='名称不能为空或重复';return
  }
  rename(plan.value,item.value.name,name)
  item.value.name=name
}
function changeOp(op){
  plan.value.steps[index.value]=newStep(op,item.value.name,item.value.input,tables.value.find(t=>t!==item.value.input)||'')
}
function append(files,i=index.value){
  if(files.length===0)return
  error.value=sourceProblem([...groups.value.flat(),...files])
  if(error.value)return
  invalidate(true);undo.value=null
  groups.value[i].push(...files)
  if(groups.value.every(a=>a.length))trial()
}
function removeFile(i){
  groups.value[index.value].splice(i,1)
  invalidate(true);undo.value=null
}
function apply(proposal){
  if(busy.value)return
  undo.value={snapshot:snapshot.value,groups:groups.value.map(a=>a.slice())}
  const saved=plan.value.assistantRules?.notes
  const generated=Array.isArray(saved)&&plan.value.instructions===saved.join('；').slice(0,2000)
  const before=plan.value
  plan.value=applyProposal(plan.value,proposal)
  if(proposal.assistantRules)plan.value.assistantRules=clone(proposal.assistantRules)
  if(generated||!plan.value.instructions?.trim()&&proposal.instructions)plan.value.instructions=proposal.instructions||''
  while(groups.value.length<plan.value.sources.length)groups.value.push([])
  const key=proposal.outputs?.length?'outputs':proposal.steps?.length?'steps':'sources'
  const last=proposal[key]?.at(-1)
  if(proposal.bindings?.length)layoutOpen.value=true
  else if(!last){select('outputs',0);layoutOpen.value=!!layout.value}
  else select(key,plan.value[key].findIndex(v=>key==='outputs'?v.sheet===last.sheet:v.name===last.name))
  appliedReview.value={referenceReview:proposal.referenceReview,ruleReview:proposal.ruleReview,changes:changeSet(before,plan.value)}
  undo.value.applied=snapshot.value
  requestId.value=0;seed.value=''
  finalPreview()
  if(notesOrigin.value!=='manual')summarizeTemplate()
  nextTick(()=>draftChanged(true))
}
function revert(){
  if(snapshot.value!==undo.value.applied&&!confirm('撤回到助手修改前的草稿，覆盖之后的手动修改？'))return
  plan.value=JSON.parse(undo.value.snapshot);groups.value=undo.value.groups;undo.value=null
  select('outputs',0);layoutOpen.value=!!layout.value;trial()
}
const compared=computed(()=>prior.value&&selected.value&&prior.value.name===selected.value.name&&prior.value.fields.join('\0')===selected.value.fields.join('\0')&&
  (section.value!=='outputs'||baseline.value?.files?.[baseline.value.index]?.key===current.value?.files?.[current.value.index]?.key))
</script>

<template>
<section class="studio panel" :class="{home}">
  <header class="bar">
    <div class="title">
      <button v-if="!home" class="link back" :disabled="!!busy||draftSaving" @click="showHome">← 新建任务</button>
      <b v-else>新建任务</b>
      <select v-if="codes.length>1" :value="code" :disabled="!!busy||draftSaving" aria-label="模板主体" @change="choose($event,true)"><option v-for="c in codes" :key="c">{{c}}</option></select>
      <template v-if="!home">
        <span class="divider-line" aria-hidden="true"></span>
        <input class="template-name" v-model.trim="title" aria-label="模板名称" placeholder="模板名称" maxlength="80" :disabled="!!busy">
        <span class="revision" :class="{dirty}">{{savedTitle}}</span>
      </template>
      <span :class="{'template-switcher':!home}">
        <span v-if="!home" class="switcher-label" aria-hidden="true">切换<svg viewBox="0 0 12 12" width="11" height="11" fill="none" stroke="currentColor" stroke-width="1.6"><path d="m2.5 4.5 3.5 3.5 3.5-3.5"/></svg></span>
        <select aria-label="打开模板" :value="draftId?'draft:'+draftId:choice" :disabled="!!busy||draftSaving" @change="choose">
          <option value="home">导入文件或打开模板</option>
          <option v-if="choice==='import'" value="import" disabled>已导入的文件</option>
          <option value="blank">＋ 空白模板</option>
          <optgroup v-if="drafts.length" label="草稿">
            <option v-for="d in drafts" :key="d.id" :value="'draft:'+d.id">{{d.title||'未命名草稿'}} · 草稿</option>
          </optgroup>
          <optgroup label="内置示例"><option v-for="(demo,key) in examples" :value="key" :key="key">{{demo.title}}</option></optgroup>
          <optgroup v-if="saved.length" label="已保存的模板"><option v-for="(v,i) in saved" :key="i" :value="String(i)">{{v.name}} · v{{v.revision}}</option></optgroup>
        </select>
      </span>
    </div>
    <div v-if="!home" class="actions">
      <input ref="layoutInput" hidden type="file" accept=".xlsx" aria-label="选择输出 Excel 模板" @change="upload($event.target.files[0]);$event.target.value=''">
      <button v-if="undo" class="undo" :disabled="!!busy" @click="revert">撤回助手修改</button>
      <button :aria-pressed="assistant" :disabled="!code" class="copilot" @click="seed='';requestId=0;assistant=!assistant">
        <FlowIcon name="sparkle"/>模板助手
      </button>
      <button :disabled="!!busy||!code" @click="trial"><FlowIcon name="trial"/>{{busy==='trial'?'试算中…':'运行试算'}}</button>
      <button :disabled="!!busy||draftSaving" @click="saveDraft">保存草稿</button>
      <button :disabled="!canSave" @click="openSave"><FlowIcon name="save"/>{{isUpgrade?'升版保存':'保存模板'}}</button>
      <button :disabled="!!busy" :aria-pressed="deliveryOpen" @click="deliveryOpen=!deliveryOpen"><FlowIcon name="settings"/>导出设置</button>
      <button class="primary" :disabled="!!busy||exporting||!isReady" @click="exportResult"><FlowIcon name="download"/>{{plan.split?'导出 ZIP':'导出 Excel'}}</button>
    </div>
  </header>
  <FlowTransfer/>
  <DesignStages v-if="code" :inert="!!busy" :home="home" :plan="plan" :current="activePhase" :layout="!!layout"
    :result="current" :awaiting="awaitingProposal" :files-ready="!home&&groups.length>0&&groups.every(g=>g.length)" @go="stageView"/>
  <FlowJob v-if="job" :job="job" @cancel="cancel" @dismiss="job=null"/>
  <dialog ref="saveModal" class="save-modal" aria-labelledby="save-title" @cancel.prevent="cancelSave">
    <form v-if="beforeSave" @submit.prevent="save">
      <h2 id="save-title">{{isUpgrade?'升版发布 · v'+revision+' → v'+(revision+1):revision?'另存为新模板 · v1':'保存为新模板 · v1'}}</h2>
      <p v-if="isUpgrade" class="preserve">原版本 v{{revision}} 将完整保留，历史运行记录不受影响。</p>
      <label>模板名称<input v-model.trim="title" maxlength="80" required :disabled="!!busy"></label>
      <label>可见范围
        <select aria-label="模板可见范围" v-model="visibility" :disabled="!!busy||scopeLocked">
          <option value="SHARED">团队共享</option><option value="RESTRICTED">指定成员</option><option value="PRIVATE">仅自己</option>
        </select>
      </label>
      <small v-if="visibility==='RESTRICTED'&&!scopeLocked">保存后可在「使用模板 → 权限设置」选择成员。</small>
      <label>模板简介
        <textarea v-model="notes" maxlength="400" rows="3" @input="editNotes" :disabled="!!busy" placeholder="概括数据来源、加工规则与输出内容"></textarea>
        <small>显示在模板市场卡片上{{isUpgrade?'，留空会沿用上一版简介':''}}</small>
      </label>
      <div class="summary-actions">
        <small role="status">{{summarizing?'正在用 AI 总结…':notesOrigin==='manual'?'手动编辑':notesOrigin==='ai'?(notesModel?'由 '+notesModel+' AI 总结':'本地规则概括'):''}}</small>
        <button type="button" class="link" :disabled="!!busy||summarizing" @click="summarizeTemplate(true)">AI 重新总结</button>
      </div>
      <label>{{isUpgrade?'版本变更说明（必填）':'版本变更说明'}}
        <textarea v-model="changeNote" :required="isUpgrade" maxlength="500" rows="4" :disabled="!!busy"
          :placeholder="isUpgrade?'请说明本次调整的规则、字段或版式':'例如：初始版本，完成基础加工与模板标注'"></textarea>
      </label>
      <p v-if="error" role="alert" class="problem">{{error}}</p>
      <footer>
        <button type="button" :disabled="!!busy" @click="cancelSave">取消</button>
        <button class="primary" :disabled="summarizing||!canSave||!title.trim()||(isUpgrade&&!changeNote.trim())">
          {{isUpgrade?'确认升版至 v'+(revision+1):'确认发布 v1'}}
        </button>
      </footer>
    </form>
  </dialog>
  <div v-if="!home&&notice" class="notice" role="status">{{notice}}</div>
  <div v-if="!home&&readOnly" class="notice" role="status">你没有此模板的编辑权限。请修改上方模板名称，另存为新模板。</div>
  <div v-else-if="!home&&revision&&saved[choice]&&!templateDirty" class="notice" role="status">
    <span v-if="historical">当前为历史版本 v{{revision}}。可修改名称另存，或前往「使用模板」对比并回滚。</span>
    <span v-else>已保存 v{{revision}}，可前往「使用模板」日常执行。</span>
    <button class="link" :disabled="!!busy" @click="handoff.toRunner({code,id:saved[choice].id})">去使用模板</button>
  </div>
  <div v-if="awaitingProposal" class="notice" role="status">当前显示导入的资料。请在助手中核对建议，应用后将自动打开最终预览。收起助手可继续手动配置。</div>
  <p v-if="error||current?.error" role="alert" class="problem">{{error||current.error}}</p>
  <div class="single-drawer" v-if="!home&&deliveryOpen&&!plan.split" :inert="!!busy">
    <SerialPicker :config="plan" :rules="rules"/>
    <b>默认将所有工作表放在一个 Excel 文件中</b>
    <button @click="startSplit">每个客户或部门单独生成一份</button>
    <span>例如 2 位客户分别收到自己的 1 份文件，下载时合并为 ZIP。</span>
  </div>
  <FlowDelivery :rules="rules" v-if="!home&&plan.split" :configure="deliveryOpen" :plan="plan" :fields="fields" :layout="!!layout" :result="current" :busy="!!busy"
    @preview="previewFile" @trial="trial" @single="single"/>
  <FlowStart v-if="home&&code" :key="session" :code="code" :saved="saved" :drafts="drafts" :busy="busy"
    @resume="switchTo('draft:'+$event)" @delete-draft="deleteDraft" @dirty="starting=$event"
    @open="switchTo" @begin="begin" @unauthorized="emit('unauthorized',$event)"/>
  <div v-else-if="code" class="workspace" :class="{withAgent:assistant}" :style="{'--assistant-width':assistantWidth+'px'}">
    <button class="tree-toggle" :aria-expanded="treeOpen" :disabled="!!busy" aria-controls="design-outline" @click="treeOpen=!treeOpen">
      <FlowIcon name="graph"/>{{treeOpen?'收起目录':'步骤目录'}}<small>{{plan.sources.length}} 个数据源 · {{plan.steps.length}} 步加工</small>
    </button>
    <aside id="design-outline" class="outline" :class="{expanded:treeOpen}" :inert="!!busy">
      <section class="views">
        <button :aria-pressed="view!=='graph'" @click="stageView('steps')"><FlowIcon name="sources"/>步骤视图</button>
        <button :aria-pressed="view==='graph'" @click="view='graph';treeOpen=false"><FlowIcon name="graph"/>流程画布</button>
      </section>
      <details v-if="proposedSteps.length" class="proposal-steps" :open="proposedSteps.length<=4">
        <summary>助手建议 · {{proposedSteps.length}} 步{{review.caution?'待核对':'待应用'}}</summary>
        <button v-for="c in proposedSteps" :key="c.name" class="link" @click="locate(c)">{{c.action}} · {{c.name}}</button>
      </details>
      <StepTree :plan="plan" :groups="groups" :result="current" :section="section" :index="index" :editing="editing"
        :changes="changes" :pending="!!review" @select="select" @add="addFromTree"/>
      <section>
        <div class="rail-head"><b>{{layout?'中间结果表':'输出表'}}</b>
          <button class="link" aria-label="添加输出表" @click="add('outputs')">＋ 添加</button>
        </div>
        <button class="node" v-for="(t,i) in plan.outputs" :key="i" :aria-pressed="editing&&section==='outputs'&&index===i" @click="select('outputs',i)">
          <span class="num"><FlowIcon name="outputs"/></span>
          <span>{{t.sheet||'未命名'}}<small>{{t.input}}</small></span>
          <small class="count" v-if="current?.outputs[i]">{{current.outputs[i].count}} 行</small>
        </button>
      </section>
      <section class="delivery">
        <div class="rail-head"><b>输出模板</b></div>
        <div class="format" :class="{active:layoutOpen&&!!layout}">
          <small>{{layout?'按 Excel 模板填充 · '+plan.bindings.length+' 处标注':plan.outputs.length+' 张输出表'}} · <span>{{plan.split?'批量打包':'单一工作簿'}}</span></small>
          <button @click="layout?openLayout():layoutInput.click()">{{layout?'查看 Excel 模板':'上传 Excel 模板'}}</button>
          <button v-if="layout&&!plan.split" class="link" :disabled="exporting||!current||!!current.error" @click="exportData">单独导出数据表</button>
        </div>
      </section>
    </aside>
    <main v-if="view==='empty'" class="canvas empty-steps" :inert="!!busy">
      <h2>加工数据</h2>
      <p>可以直接使用原表，也可以先筛选、计算或汇总。选择操作后可指定输入表。</p>
      <div class="actions">
        <button v-for="(label,op) in operations" :key="op" @click="add('steps',op)">{{label}}</button>
      </div>
      <button class="primary" @click="stageView('outputs')">{{layout?'直接标注模板':'直接配置输出'}} →</button>
    </main>
    <main v-else-if="view==='inspect'&&inspection" class="canvas inspecting">
      <div class="edit-top">
        <h2>{{inspection.title}}</h2>
        <small>助手建议 · 尚未应用</small>
      </div>
      <template v-if="previousStep">
        <b>当前规则</b><p>{{description(previousStep)}}</p>
      </template>
      <b>建议{{inspection.action||'配置'}}</b><p>{{inspection.text}}</p>
      <p v-if="inspection.stage">本地试算 {{inspection.stage.rows}} 行 · {{inspection.stage.columns}} 列</p>
      <button @click="view='edit'">返回草稿</button>
    </main>
    <main v-else-if="view==='graph'" class="canvas" :inert="!!busy">
      <FlowGraph :plan="plan" :layout="layout" :result="current" @select="select" @layout="openLayout" @add="(op,input)=>add('steps',op,input)"/>
    </main>
    <main v-else-if="view==='final'" class="canvas final-view" :inert="!!busy">
      <div class="edit-top">
        <h2>最终预览 · {{current?.workbook?.sheets.length||0}} 张工作表</h2>
        <div class="actions">
          <button v-if="layout" class="link" @click="downloadTemplate"><FlowIcon name="download"/>下载原始版式</button>
          <button v-if="layout" @click="editLayout"><FlowIcon name="edit"/>调整模板标注</button>
        </div>
      </div>
      <details class="rules">
        <summary>{{totalFiles}} 份文件 → {{plan.steps.length}} 步加工 → {{layout?layout.file.name:'Excel 工作簿'}} · 查看规则</summary>
        <p v-if="plan.instructions">{{plan.instructions}}</p>
        <button v-for="(s,i) in plan.sources" :key="s.name" @click="select('sources',i)">{{s.name}} · {{groups[i].map(file=>file.name).join('、')}}</button>
        <button v-for="(s,i) in plan.steps" :key="i" @click="select('steps',i)">{{i+1}}. {{description(s)}}</button>
        <template v-if="layout">
          <p v-for="sheet in layout.book.sheets" :key="sheet.name">{{sheet.name}} ← {{[...new Set(plan.bindings.filter(b=>b.sheet===sheet.name).map(b=>b.input))].join('、')||'未标注'}}</p>
        </template>
        <template v-else><p v-for="s in plan.outputs" :key="s.sheet">{{s.sheet}} · {{description(s)}}</p></template>
      </details>
      <p v-if="layout?.removed.length" class="problem">以下公式不支持，导入时已移除。{{layout.removed.join('、')}}</p>
      <TracePreview v-if="current?.workbook" :result="current" :traces="traces" :layout="!!layout" :target="originCell?.target"
        @focus="originCell=null" @locate="locate" @follow="follow"/>
      <p v-else>请核对配置并重新运行试算。</p>
    </main>
    <main v-else-if="layoutOpen&&layout" :inert="!!busy" class="canvas">
      <FlowLayout ref="layoutEditor" :key="session" :layout="layout" :bindings="plan.bindings" :result="current?.workbook"
        :trial-result="current" :traces="traces" @locate="locate" @follow="follow"
        :fields="fields" :ready="!!Object.keys(fields).length" @annotate="annotate" @trial="trial" @bind="bind"
        @remove="b=>plan.bindings=plan.bindings.filter(v=>v!==b)" @detach="detach" @upload="layoutInput.click()"/>
    </main>
    <main v-else-if="item" :inert="!!busy" class="canvas step-canvas">
      <section v-if="revision&&groups.some(a=>!a.length)" class="refill">
        <b>为已保存的模板补充数据</b>
        <div v-for="(src,i) in plan.sources" :key="i">
          <span>{{src.name}} · {{src.sheet||'第一张表'}} · 第 {{src.header}} 行</span>
          <label v-if="!groups[i].length"><input class="sr-file" type="file" accept=".xlsx,.xls,.csv" multiple :aria-label="'补充 '+src.name"
            @change="append([...$event.target.files],i);$event.target.value=''">选择文件</label>
          <small v-else>已选 {{groups[i].length}} 份</small>
        </div>
      </section>
      <div class="edit-top">
        <h2>{{section==='steps'?String(index+1).padStart(2,'0')+' · '+item.name:sections[section]+' · '+(item.name||item.sheet)}}</h2>
        <div class="actions">
          <button v-if="originCell" class="link" @click="finalPreview">← 返回 {{originCell.target.sheet}} {{originCell.target.cell}}</button>
          <button v-if="selected" class="edit-toggle" :aria-expanded="editorOpen" @click="editorOpen=!editorOpen">
            <FlowIcon name="edit"/>{{editorOpen?'收起配置':section==='steps'?'编辑规则':'编辑配置'}}
          </button>
          <template v-if="section==='steps'&&(editorOpen||!selected)">
            <button class="link" :disabled="index===0" @click="move(-1)">上移</button>
            <button class="link" :disabled="index===plan.steps.length-1" @click="move(1)">下移</button>
          </template>
          <button class="link" v-if="(editorOpen||!selected)&&(section==='steps'||plan[section].length>1)" @click="remove">删除</button>
        </div>
      </div>
      <FlowEditor v-if="editorOpen||!selected" :key="session+'-'+section+index" :section="section" :item="item" :fields="fields" :files="groups[index]||[]" :tables="tables"
        @rename="changeName" @op="changeOp" @files="append" @remove-file="removeFile"/>
      <StepResult v-if="selected" :selected="selected" :item="item" :section="section" :plan="plan" :layout="!!layout"
        :result="current" :prior="compared?prior:null" :traces="traces" :focus="focus" :trace="originCell?.trace"
        @follow="follow" @preview="showCell" @locate="locate"/>
      <section v-else class="result">
        <div class="placeholder">
          <p v-if="busy">正在读取数据…</p>
          <p v-else-if="current?.error">请先修正上方提示。点击已完成的步骤仍可查看中间结果。</p>
          <p v-else>{{totalFiles?'配置已更新，请运行试算查看结果。':'选择左侧数据源，添加 Excel 文件后即可试算。'}}</p>
        </div>
      </section>
    </main>
    <AssistantDivider v-if="assistant" @resize="assistantWidth=$event"/>
    <FlowCopilot v-if="assistant" :preparing="['import','open','init'].includes(busy)" :context="context" :book="layout?.book" :request-id="requestId" :key="session" :code="code" :plan="plan" :fields="fields" :locked="!!busy"
      @unauthorized="emit('unauthorized',$event)" @apply="apply" @close="assistant=false;seed='';requestId=0"/>
  </div>
</section>
</template>
<style src="./flow.css"></style>
<style scoped>
.studio.home{display:flex;flex-direction:column}
@media(min-width:1051px){
  .studio .workspace.withAgent{
    position:relative;
    grid-template-columns:clamp(200px,calc((100% - var(--assistant-width)) * .35),236px) minmax(0,1fr) var(--assistant-width)
  }
  .workspace.withAgent .canvas{padding-inline:clamp(12px,3%,20px);overflow-x:auto}
}
.inspecting{overflow-wrap:anywhere}
.inspecting p{margin:5px 0 16px;line-height:1.8;color:var(--secondary)}
.inspecting small{color:#925308}
.tree-toggle{display:none}
@media(max-width:720px){
  .studio .outline:not(.expanded){display:none}
  .studio .outline.expanded{max-height:55dvh}
  .studio .tree-toggle{display:flex;align-items:center;gap:7px;text-align:left;height:39px;background:#f8fbfa;color:var(--green);border:0;border-bottom:var(--edge);border-radius:0}
  .tree-toggle small{margin-left:auto}
  .tree-toggle:after{content:'';border-right:1.5px solid;border-bottom:1.5px solid;transform:rotate(45deg);width:6px;height:6px;margin:0 4px 3px}
  .tree-toggle[aria-expanded=true]:after{transform:rotate(225deg);margin-bottom:-2px}
  .studio .bar .title .divider-line{display:none}
  .studio .workspace{min-height:0;align-content:start}
}
.step-canvas .edit-top{scroll-margin-top:90px}
.step-canvas .edit-top h2{font-size:17px}
.step-canvas .edit-top button.edit-toggle{display:inline-flex;align-items:center;gap:5px;height:30px;color:var(--green);font-size:12px}
.step-canvas>.edit-top+.result{margin-top:12px}
.proposal-steps{padding:8px 6px;margin-top:10px;background:#fff7e8;color:#87530a;font-size:12px;border-radius:6px}
.proposal-steps button.link{display:block;text-align:left;color:inherit;overflow-wrap:anywhere;white-space:normal}
.proposal-steps summary{font-weight:600}
.empty-steps p,.empty-steps .actions{margin:14px 0;color:var(--secondary)}
.empty-steps .actions button{font-size:13px;height:32px}
.save-modal{width:min(calc(100% - 24px),510px);max-height:92dvh;padding:24px;border:var(--edge);border-radius:14px;color:inherit;box-shadow:0 16px 52px #10201925}
.save-modal::backdrop{background:#10201952}
.save-modal h2{font-size:18px}
.save-modal form,.save-modal label{display:grid;gap:16px;grid-template-columns:minmax(0,1fr)}
.save-modal label{gap:6px;font-weight:550}
.save-modal label :is(input,textarea,select,small){font-weight:400}
.save-modal textarea{font:inherit;font-weight:400;resize:vertical;padding:10px;border:1px solid var(--border-input);border-radius:6px}
.summary-actions{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-top:-12px}
.summary-actions small{color:var(--green)}
.studio .bar{flex-wrap:wrap}
.save-modal footer{display:flex;justify-content:flex-end;gap:8px;padding-top:16px;border-top:var(--edge)}
.preserve{background:var(--soft);color:var(--green);padding:10px 12px;border-radius:7px}
@media(prefers-reduced-motion:no-preference){.save-modal[open]{animation:appear .16s ease-out}}
</style>
