<script setup>
import FlowJob from './FlowJob.vue'
import {useFlowJob} from './flowJobs.js'
import {sourceProblem} from './flowImport.js'
import FlowIcon from './FlowIcon.vue'
import {computed,provide,inject,defineAsyncComponent,onMounted,ref,shallowRef,watch} from 'vue'
import {api} from './api.js'
import {useApiActions} from './useApiActions.js'
import {readChat,saveChat,operations,sections,examples,clone,source,output,blank,newStep,applyProposal,description,rename,emptyFilterError} from './flow.js'
import FlowLayout from './FlowLayout.vue'
import FlowEditor from './FlowEditor.vue'
import FlowStart from './FlowStart.vue'
import FlowGraph from './FlowGraph.vue'
import WorkbookPreview from './WorkbookPreview.vue'
import SerialPicker from './SerialPicker.vue'
import FlowDelivery from './FlowDelivery.vue'
const FlowCopilot=defineAsyncComponent(()=>import('./FlowCopilot.vue'))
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
const starting=ref(false),seed=ref(''),fileVersion=ref(0),initialPlan=ref(''),changesOnly=ref(false)
const title=ref(''),baseName=ref(''),revision=ref(0),base=ref(''),notice=ref('')
const plan=ref(blank()),groups=ref([]),section=ref('sources'),index=ref(0),assistant=ref(false)
const current=shallowRef(null),baseline=shallowRef(null),undo=shallowRef(null),row=ref(-1)
const view=ref('edit'),deliveryOpen=ref(false)
function openLayout(){view.value='edit';layoutOpen.value=true}
async function finalPreview(){
  if(awaitingProposal.value)return
  if(!current.value?.workbook)await trial()
  if(current.value?.workbook){view.value='final';layoutOpen.value=false}
  else if(layout.value&&!current.value?.error)openLayout()
}
function downloadTemplate(){
  const a=document.createElement('a')
  a.href=URL.createObjectURL(layout.value.file);a.download=layout.value.file.name
  a.click();setTimeout(()=>URL.revokeObjectURL(a.href),1000)
}
const layout=shallowRef(null),layoutOpen=ref(false),layoutInput=ref(null),layoutChanged=ref(false),requestId=ref(0)
const snapshot=computed(()=>JSON.stringify(plan.value))
const dirty=computed(()=>home.value?starting.value:!!base.value&&(visibility.value!==initialVisibility.value||notes.value!==initialNotes.value||layoutChanged.value||snapshot.value!==base.value||title.value!==baseName.value))
const item=computed(()=>plan.value[section.value][index.value])
const tables=computed(()=>[...plan.value.sources,...plan.value.steps.slice(0,section.value==='steps'?index.value:undefined)].map(t=>t.name))
const resultFor=(result,key,i)=>key==='outputs'?result?.outputs[i]:result?.stages.find(s=>s.name===plan.value[key][i]?.name)
const selected=computed(()=>resultFor(current.value,section.value,index.value))
const prior=computed(()=>resultFor(baseline.value,section.value,index.value))
const fields=shallowRef({}),fieldEnums=shallowRef({})
const totalFiles=computed(()=>groups.value.flat().length)
const awaitingProposal=computed(()=>choice.value==='import'&&assistant.value&&!!requestId.value&&initialPlan.value===snapshot.value)
const isReady=computed(()=>!awaitingProposal.value&&!!current.value&&!current.value.error&&(!layout.value||!!current.value.workbook))
const isUpgrade=computed(()=>revision.value>0&&title.value===baseName.value)
const readOnly=computed(()=>isUpgrade.value&&!saved.value[choice.value]?.canEdit)
const scopeLocked=computed(()=>isUpgrade.value&&!saved.value[choice.value]?.canManage)
watch(scopeLocked,locked=>{if(locked)visibility.value=initialVisibility.value})
const historical=computed(()=>isUpgrade.value&&saved.value.some(t=>t.name===baseName.value&&t.revision>revision.value))
const canSave=computed(()=>!readOnly.value&&!historical.value&&!busy.value&&isReady.value&&(!isUpgrade.value||dirty.value))
const savedTitle=computed(()=>isUpgrade.value?'v'+revision.value:'新模板')
watch(dirty,v=>emit('dirty',v))
watch(snapshot,()=>invalidate(),{flush:'sync'})
function invalidate(reset=false){
  if(reset){baseline.value=null;fields.value={};fieldEnums.value={};fileVersion.value++}
  else if(current.value&&!current.value.error)baseline.value=current.value
  current.value=null;row.value=-1;notice.value='';error.value=''
}
function select(key,i){view.value='edit';layoutOpen.value=false;section.value=key;index.value=i;row.value=-1;changesOnly.value=false}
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
    layout.value={file,...inspected}
    requestId.value=0;session.value++;undo.value=null;layoutChanged.value=true
    plan.value.bindings=[];openLayout()
    if(groups.value.every(a=>a.length))await evaluate()
  })
}
function form(definition=snapshot.value){
  const body=new FormData()
  body.set('code',code.value);body.set('plan',definition)
  body.set('name',title.value||'未命名模板')
  if(!dirty.value&&revision.value&&saved.value[choice.value])body.set('templateId',saved.value[choice.value].id)
  if(layout.value)body.set('layout',layout.value.file)
  groups.value.forEach((files,i)=>files.forEach(file=>body.append('source'+i,file)))
  return body
}
async function previewProposal(changes){
  const next=applyProposal(plan.value,changes)
  const res=await api.flowTrial(form(JSON.stringify(next)))
  const zeroError=!res.error?emptyFilterError(next,res.stages):''
  return {error:res.error||zeroError||null,availableColumns:Object.fromEntries(res.stages.map(s=>[s.name,s.fields])),outputs:res.outputs.map(o=>({
    sheet:o.name,rows:o.count,before:current.value?.outputs.find(v=>v.name===o.name)?.count
  })),workbook:res.workbook,filled:!!layout.value&&!!res.workbook,files:res.files?.length}
}
const chatKey=computed(()=>'flow-chat:'+code.value+':'+(saved.value[choice.value]?.id||choice.value))
function forgetChat(){
  assistant.value=false
  saveChat(chatKey.value,null)
  history.replaceState({...history.state,flowChat:null},'')
}
watch([assistant,chatKey],()=>{
  // Keep only a navigation pointer and import schema. Files, trials and proposals are never persisted.
  const flowChat=assistant.value&&!home.value?{code:code.value,id:saved.value[choice.value]?.id,choice:choice.value,
    user:props.grants.user.username,sources:choice.value==='import'?clone(plan.value.sources):undefined}:null
  history.replaceState({...history.state,flowChat},'')
})
const context=computed(()=>({chatKey:chatKey.value,seed:seed.value,version:fileVersion.value,fieldEnums:fieldEnums.value,preview:previewProposal,
  imported:!plan.value.steps.length&&!!initialPlan.value&&initialPlan.value===snapshot.value&&!revision.value}))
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
  const res=await api.flowTrial(body)
  // A failed split still has usable upstream fields for correcting the key mapping.
  fields.value=Object.fromEntries(res.stages.map(s=>[s.name,s.fields]))
  fieldEnums.value=Object.fromEntries(res.stages.filter(s=>s.enums&&Object.keys(s.enums).length).map(s=>[s.name,s.enums]))
  current.value=res;row.value=-1
}
function trial(){return run('trial',evaluate)}
async function load(value){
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
    const file=demo?.layout?await api.flowExample(code.value,demo.layout,demo.layout==='master'?'master':'客户对账单'):await api.savedLayout(code.value,record.id)
    original={file,...await api.inspectLayout(code.value,file)}
  }
  layout.value=original;layoutChanged.value=false;requestId.value=0
  seed.value='';initialPlan.value='';assistant.value=false
  visibility.value=initialVisibility.value=record?.visibility||'SHARED'
  notes.value=initialNotes.value=record?.description||''
  choice.value=value
  title.value=baseName.value=demo?.title||record?.name||'未命名模板'
  revision.value=record?.revision||0
  plan.value=next;groups.value=files;undo.value=null;session.value++
  base.value=snapshot.value;invalidate(true)
  select(demo?'outputs':'sources',0)
  layoutOpen.value=!!demo?.layout
  if(demo)await evaluate()
  if(value==='master'&&current.value?.workbook)await finalPreview()
}
async function open(codeValue){
  const list=await api.flows(codeValue)
  saved.value=list;code.value=codeValue
  await load('home')
}
function begin({plan:next,groups:files,goal,ai,layout:original,reference,sampleTitle}){
  run('import',async()=>{
    saveChat('flow-chat:'+code.value+':import',null)
    choice.value='import';title.value=baseName.value=sampleTitle||(next.sources.length===1?next.sources[0].name:'合成工作簿')
    revision.value=0;visibility.value=initialVisibility.value='SHARED';notes.value=initialNotes.value=''
    plan.value=next;groups.value=files;layout.value=original
    if(original&&!reference)plan.value.bindings=[]
    layoutChanged.value=false;session.value++;undo.value=null;requestId.value=0
    base.value='{}';initialPlan.value=snapshot.value
    invalidate(true);select('outputs',0);layoutOpen.value=!!original
    seed.value=goal;assistant.value=false
    if(!files.flat().length)return
    await evaluate()
    if(current.value.error){select('sources',Math.min(current.value.stages.length,next.sources.length-1));return}
    if(reference){
      view.value='graph';layoutOpen.value=false
      notice.value='已载入询证函预设规则。请核对助手建议的变更。'
    }
    assistant.value=ai
    if(ai&&(goal||original))requestId.value++
  })
}
onMounted(()=>run('init',async()=>{
  codes.value=props.grants.publishers
  rules.value=await api.serials()
  if(!codes.value.length)throw Error('当前账号没有可用主体')
  const target=handoff.takeStudio()
  const resume=!target&&history.state?.flowChat
  const restore=resume&&resume.user===props.grants.user.username&&codes.value.includes(resume.code)
  await open(target?.code||(restore?resume.code:codes.value[0]))
  if(target?.id){
    const i=saved.value.findIndex(t=>t.id===target.id)
    if(i<0)throw Error('未找到该模板版本')
    await load(String(i))
  }else if(restore&&readChat('flow-chat:'+code.value+':'+(resume.id||resume.choice))){
    const value=resume.id?String(saved.value.findIndex(t=>t.id===resume.id)):resume.choice
    if(value==='-1')return
    await load(value)
    if(value==='import'&&resume.sources?.length){
      plan.value.sources=resume.sources
      plan.value.outputs=resume.sources.map(s=>output(s.name,s.name))
      groups.value=resume.sources.map(()=>[])
      base.value=snapshot.value
    }
    if(!totalFiles.value)notice.value='对话已恢复。请重新选择本次试算所需的文件。'
    assistant.value=true
  }
}))
function choose(event,isCode=false){
  const value=event.target.value
  event.target.value=isCode?code.value:choice.value
  switchTo(value,isCode)
}
function switchTo(value,isCode=false){
  if(dirty.value&&!confirm('切换会放弃当前草稿，继续吗？'))return
  forgetChat()
  run('open',()=>isCode?open(value):load(value))
}
function openSave(){
  beforeSave.value={title:title.value,notes:notes.value,visibility:visibility.value}
  error.value=''
  saveModal.value.showModal()
}
function cancelSave(){
  if(busy.value)return
  title.value=beforeSave.value.title
  notes.value=beforeSave.value.notes
  visibility.value=beforeSave.value.visibility
  changeNote.value=''
  error.value=''
  saveModal.value.close()
  beforeSave.value=null
}
function save(){
  if(!canSave.value||!title.value.trim()||(isUpgrade.value&&!changeNote.value.trim()))return
  return run('save',async()=>{
    const body=form()
    body.set('name',title.value);body.set('base',isUpgrade.value?revision.value:0)
    body.set('changeNote',changeNote.value.trim())
    body.set('visibility',visibility.value);body.set('description',notes.value)
    const v=await api.flowSave(body)
    initialVisibility.value=visibility.value
    initialNotes.value=notes.value=notes.value.trim()||(isUpgrade.value?initialNotes.value:'')
    changeNote.value=''
    saveModal.value.close()
    beforeSave.value=null
    const previousKey=chatKey.value
    revision.value=v.revision;base.value=snapshot.value;baseName.value=title.value
    layoutChanged.value=false
    saved.value=await api.flows(code.value)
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
  plan.value=applyProposal(plan.value,proposal)
  if(!plan.value.instructions?.trim()&&proposal.instructions)plan.value.instructions=proposal.instructions
  while(groups.value.length<plan.value.sources.length)groups.value.push([])
  const key=proposal.outputs?.length?'outputs':proposal.steps.length?'steps':'sources'
  const last=proposal[key]?.at(-1)
  if(proposal.bindings?.length)layoutOpen.value=true
  else if(!last){select('outputs',0);layoutOpen.value=!!layout.value}
  else select(key,plan.value[key].findIndex(v=>key==='outputs'?v.sheet===last.sheet:v.name===last.name))
  undo.value.applied=snapshot.value
  requestId.value=0;seed.value=''
  finalPreview()
}
function revert(){
  if(snapshot.value!==undo.value.applied&&!confirm('撤回到助手修改前的草稿，覆盖之后的手动修改？'))return
  plan.value=JSON.parse(undo.value.snapshot);groups.value=undo.value.groups;undo.value=null
  select('outputs',0);layoutOpen.value=!!layout.value;trial()
}
const compared=computed(()=>prior.value&&selected.value&&prior.value.name===selected.value.name&&prior.value.fields.join('\0')===selected.value.fields.join('\0')&&
  (section.value!=='outputs'||baseline.value?.files?.[baseline.value.index]?.key===current.value?.files?.[current.value.index]?.key))
const visibleRows=computed(()=>(selected.value?.rows||[]).map((r,i)=>({r,i})).filter(({r,i})=>
  !changesOnly.value||!compared.value||r.values.some((v,j)=>prior.value.rows[i]?.values[j]!==v)))
</script>

<template>
<section class="studio panel">
  <header class="bar">
    <div class="title">
      <button v-if="!home" class="link back" :disabled="!!busy" @click="switchTo('home')">← 新建任务</button>
      <b v-else>新建任务</b>
      <select v-if="codes.length>1" :value="code" :disabled="!!busy" aria-label="模板主体" @change="choose($event,true)"><option v-for="c in codes" :key="c">{{c}}</option></select>
      <template v-if="!home">
        <span class="divider-line" aria-hidden="true"></span>
        <input class="template-name" v-model.trim="title" aria-label="模板名称" placeholder="模板名称" maxlength="80" :disabled="!!busy">
        <span class="revision" :class="{dirty}">{{savedTitle}}{{dirty?' · 未保存':''}}</span>
      </template>
      <span :class="{'template-switcher':!home}">
        <span v-if="!home" class="switcher-label" aria-hidden="true">切换<svg viewBox="0 0 12 12" width="11" height="11" fill="none" stroke="currentColor" stroke-width="1.6"><path d="m2.5 4.5 3.5 3.5 3.5-3.5"/></svg></span>
        <select aria-label="打开模板" :value="choice" :disabled="!!busy" @change="choose">
          <option value="home">导入文件或打开模板</option>
          <option v-if="choice==='import'" value="import" disabled>已导入的文件</option>
          <option value="blank">＋ 空白模板</option>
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
      <button :disabled="!canSave" @click="openSave"><FlowIcon name="save"/>{{isUpgrade?'升版保存':'保存模板'}}</button>
      <button :disabled="!!busy" :aria-pressed="deliveryOpen" @click="deliveryOpen=!deliveryOpen"><FlowIcon name="settings"/>导出设置</button>
      <button class="primary" :disabled="!!busy||exporting||!isReady" @click="exportResult"><FlowIcon name="download"/>{{plan.split?'导出 ZIP':'导出 Excel'}}</button>
    </div>
  </header>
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
        <input v-model="notes" maxlength="200" :disabled="!!busy" placeholder="例如：导入底稿与 FBL5N 明细自动核对并批量生成询证函">
        <small>显示在模板市场卡片上{{isUpgrade?'，留空会沿用上一版简介':''}}</small>
      </label>
      <label>{{isUpgrade?'版本变更说明（必填）':'版本变更说明'}}
        <textarea v-model="changeNote" :required="isUpgrade" maxlength="500" rows="4" :disabled="!!busy"
          :placeholder="isUpgrade?'请说明本次调整的规则、字段或版式':'例如：初始版本，完成基础加工与模板标注'"></textarea>
      </label>
      <p v-if="error" role="alert" class="problem">{{error}}</p>
      <footer>
        <button type="button" :disabled="!!busy" @click="cancelSave">取消</button>
        <button class="primary" :disabled="!canSave||!title.trim()||(isUpgrade&&!changeNote.trim())">
          {{isUpgrade?'确认升版至 v'+(revision+1):'确认发布 v1'}}
        </button>
      </footer>
    </form>
  </dialog>
  <div v-if="!home&&notice" class="notice" role="status">{{notice}}</div>
  <div v-if="!home&&readOnly" class="notice" role="status">你没有此模板的编辑权限。请修改上方模板名称，另存为新模板。</div>
  <div v-else-if="!home&&revision&&saved[choice]&&!dirty" class="notice" role="status">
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
  <FlowStart v-if="home&&code" :key="session" :code="code" :saved="saved" :busy="busy" @dirty="starting=$event"
    @open="switchTo" @begin="begin" @unauthorized="emit('unauthorized',$event)"/>
  <div v-else-if="code" class="workspace" :class="{withAgent:assistant}">
    <aside class="outline" :inert="!!busy">
      <section class="views">
        <button :disabled="awaitingProposal" :aria-pressed="view==='final'" @click="finalPreview"><FlowIcon name="preview"/>最终预览</button>
        <button :aria-pressed="view==='graph'" @click="view='graph'"><FlowIcon name="graph"/>流程画布</button>
      </section>
      <section v-for="(label,key) in sections" :key="key">
        <div class="rail-head"><b>{{layout&&key==='outputs'?'中间结果表':label}}</b>
          <select v-if="key==='steps'" aria-label="添加加工步骤" value="" @change="if($event.target.value)add(key,$event.target.value);$event.target.value=''">
            <option value="">＋ 添加</option><option v-for="(op,k) in operations" :key="k" :value="k">{{op}}</option>
          </select>
          <button v-else class="link" :aria-label="'添加'+label" @click="add(key)">＋ 添加</button>
        </div>
        <button class="node" v-for="(t,i) in plan[key]" :key="i" :aria-pressed="view==='edit'&&!layoutOpen&&section===key&&index===i" @click="select(key,i)">
          <span class="num" v-if="key==='steps'">{{String(i+1).padStart(2,'0')}}</span>
          <span class="num" v-else><FlowIcon :name="key"/></span>
          <span>{{t.name||t.sheet||'未命名'}}<small>{{key==='sources'?groups[i]?.length+' 份文件':key==='steps'?operations[t.op]:t.input}}</small></span>
          <small class="count" v-if="resultFor(current,key,i)">{{resultFor(current,key,i).count}} 行</small>
        </button>
        <small class="empty" v-if="!plan[key].length">按需添加{{label}}</small>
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
    <main v-if="view==='graph'" class="canvas" :inert="!!busy">
      <FlowGraph :plan="plan" :layout="layout" :result="current" @select="select" @layout="openLayout" @add="(op,input)=>add('steps',op,input)"/>
    </main>
    <main v-else-if="view==='final'" class="canvas final-view" :inert="!!busy">
      <div class="edit-top">
        <h2>最终预览 · {{current?.workbook?.sheets.length||0}} 张工作表</h2>
        <div class="actions">
          <button v-if="layout" class="link" @click="downloadTemplate"><FlowIcon name="download"/>下载原始版式</button>
          <button v-if="layout" @click="openLayout"><FlowIcon name="edit"/>调整模板标注</button>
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
      <WorkbookPreview v-if="current?.workbook" :result="current.workbook"/>
      <p v-else>请核对配置并重新运行试算。</p>
    </main>
    <main v-else-if="layoutOpen&&layout" :inert="!!busy" class="canvas">
      <FlowLayout :key="session" :layout="layout" :bindings="plan.bindings" :result="current?.workbook"
        :fields="fields" :ready="!!Object.keys(fields).length" @annotate="annotate" @trial="trial" @bind="bind"
        @remove="b=>plan.bindings=plan.bindings.filter(v=>v!==b)" @detach="detach" @upload="layoutInput.click()"/>
    </main>
    <main v-else-if="item" :inert="!!busy" class="canvas">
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
        <h2>{{sections[section]}} · {{item.name||item.sheet}}</h2>
        <div>
          <template v-if="section==='steps'">
            <button class="link" :disabled="index===0" @click="move(-1)">上移</button>
            <button class="link" :disabled="index===plan.steps.length-1" @click="move(1)">下移</button>
          </template>
          <button class="link" v-if="section==='steps'||plan[section].length>1" @click="remove">删除</button>
        </div>
      </div>
      <FlowEditor :key="session+'-'+section+index" :section="section" :item="item" :fields="fields" :files="groups[index]||[]" :tables="tables"
        @rename="changeName" @op="changeOp" @files="append" @remove-file="removeFile"/>
      <section class="result">
        <div class="edit-top">
          <h2>试算结果</h2>
          <small>{{totalFiles}} 份文件 · {{plan.steps.length}} 步加工 · {{plan.outputs.length}} 张输出表</small>
        </div>
        <template v-if="selected">
          <p class="description">{{description(item)}}</p>
          <p v-if="current?.files">{{section==='outputs'&&!layout?'当前文件 · '+current.files[current.index].name:'这里显示所有文件的合并数据。'+(layout?'请在最终预览中切换文件。':'请点选输出表核对分组。')}}</p>
          <p v-for="note in selected.notes" :key="note">{{note}}</p>
          <p v-if="compared">上次 {{prior.count}} 行 → 本次 {{selected.count}} 行。按相同位置对比。
            <label><input type="checkbox" v-model="changesOnly">只看变化行</label></p>
          <div class="data-scroll">
            <table aria-label="步骤试算结果">
              <thead><tr><th>来源</th><th v-for="f in selected.fields" :key="f">{{f}}</th></tr></thead>
              <tbody>
                <tr v-for="{r,i} in visibleRows" :key="i" :class="{active:row===i}" @click="row=i">
                  <td><button class="link" :aria-label="'查看第 '+(i+1)+' 行来源'">{{r.originCount}} 行</button></td>
                  <td v-for="(v,j) in r.values" :key="j" :class="{changed:compared&&prior.rows[i]?.values[j]!==v}"
                    :title="compared?'上次 '+(prior.rows[i]?.values[j]??'无'):v">{{v||'—'}}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <p>共 {{selected.count}} 行，预览前 30 行。点击行查看来源。{{changesOnly&&compared?'其中 '+visibleRows.length+' 行有变化。':''}}</p>
          <div v-if="selected.rows[row]" class="origin">
            <b>第 {{row+1}} 行来自 {{selected.rows[row].originCount}} 条记录</b>
            <p v-for="(o,i) in selected.rows[row].origins" :key="i"><strong>{{o.source}}</strong><span>{{o.file}} · {{o.sheet}}</span><span>第 {{o.row}} 行</span></p>
            <small v-if="selected.rows[row].originCount>30">这里只展示前 30 条来源。</small>
          </div>
        </template>
        <div v-else class="placeholder">
          <p v-if="busy">正在读取数据…</p>
          <p v-else-if="current?.error">请先修正上方提示。点击已完成的步骤仍可查看中间结果。</p>
          <p v-else>{{totalFiles?'配置已更新，请运行试算查看结果。':'选择左侧数据源，添加 Excel 文件后即可试算。'}}</p>
        </div>
      </section>
    </main>
    <FlowCopilot v-if="assistant" :context="context" :book="layout?.book" :request-id="requestId" :key="session" :code="code" :plan="plan" :fields="fields" :locked="!!busy"
      @unauthorized="emit('unauthorized',$event)" @apply="apply" @close="assistant=false;seed='';requestId=0"/>
  </div>
</section>
</template>
<style src="./flow.css"></style>
<style scoped>
.save-modal{width:min(calc(100% - 24px),510px);max-height:92dvh;padding:24px;border:var(--edge);border-radius:14px;color:inherit;box-shadow:0 16px 52px #10201925}
.save-modal::backdrop{background:#10201952}
.save-modal h2{font-size:18px}
.save-modal form,.save-modal label{display:grid;gap:16px;grid-template-columns:minmax(0,1fr)}
.save-modal label{gap:6px;font-weight:550}
.save-modal label :is(input,textarea,select,small){font-weight:400}
.save-modal textarea{font:inherit;font-weight:400;resize:vertical;padding:10px;border:1px solid var(--border-input);border-radius:6px}
.save-modal footer{display:flex;justify-content:flex-end;gap:8px;padding-top:16px;border-top:var(--edge)}
.preserve{background:var(--soft);color:var(--green);padding:10px 12px;border-radius:7px}
@media(prefers-reduced-motion:no-preference){.save-modal[open]{animation:appear .16s ease-out}}
</style>
