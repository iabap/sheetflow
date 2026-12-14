<script setup>
import {computed,ref,onBeforeUnmount,watch,nextTick} from 'vue'
import {useAgent} from '@copilotkit/vue/v2'
import FlowIcon from './FlowIcon.vue'
import WorkbookPreview from './WorkbookPreview.vue'
import {api} from './api.js'
import {sections,description,reviewChanges,clone,modes,layoutHints,layoutPrompt,projectedFields,suggestionProblem,matchDetailHeaders,resolveBindingSources,normalizeProposal} from './flow.js'
const props=defineProps({context:Object,book:Object,requestId:Number,plan:Object,fields:Object,locked:Boolean})
const emit=defineEmits(['apply','close','unauthorized'])
const {agent}=useAgent({agentId:'designer'})
const question=ref(''),busy=ref(false),failure=ref(''),proposal=ref(null),base=ref(''),messages=ref([])
// Keep the agent history intact, including the exact coordinates it needs for follow-ups.
const automaticIds=new Set()
function displayMessages(history){
  messages.value=clone(history).map(m=>automaticIds.has(m.id)
    ? {...m,content:'请结合当前数据源与 Excel 模板，自动建议单元格标注与加工配置。'}
    : m)
}
const marks=computed(()=>proposal.value?.bindings||[])
const columns=ref({}),oneClick=ref(false)
const check=ref(null),checking=ref(false),replace=ref(false)
const thread=ref(null),candidate=ref(null)
async function showLatest(){
  await nextTick()
  if(thread.value)thread.value.scrollTop=thread.value.scrollHeight
}
const previewKey=computed(()=>JSON.stringify([props.plan,props.fields,props.context.version]))
const problem=b=>suggestionProblem(props.book,b,columns.value,marks.value,oneClick.value)
const eligible=computed(()=>marks.value.filter(b=>!problem(b)))
const unmarked=computed(()=>props.book?.sheets.map(s=>s.name).filter(name=>
  ![...(props.plan.bindings||[]),...eligible.value].some(b=>b.sheet===name))||[])
const pending=computed(()=>!!proposal.value?.split||marks.value.length||Object.keys(sections).some(k=>proposal.value?.[k]?.length))
const outdated=computed(()=>base.value!==previewKey.value)
const patch=computed(()=>({...proposal.value,bindings:eligible.value,replaceOutputs:replace.value}))
const review=computed(()=>reviewChanges(props.plan,patch.value))
const visibleMarks=computed(()=>[...review.value.changed.bindings,...marks.value.filter(b=>problem(b))])
const canApply=computed(()=>!!proposal.value?.split||eligible.value.length||Object.keys(sections).some(k=>proposal.value?.[k]?.length))
let closed=false
async function verify(){
  check.value=null
  if(!canApply.value||outdated.value||closed)return
  checking.value=true
  try{check.value=await props.context.preview(patch.value)}
  catch(e){
    if(e.status===401)emit('unauthorized',e.message)
    check.value={error:e.message}
  }finally{checking.value=false;showLatest()}
}
const suggestion=computed(()=>props.book?'根据模板表头和当前数据源，帮我配置加工步骤并自动标注空白明细行和合计。':props.fields['计算未收款']?'增加一张未收款大于 0 的清单，保留原来的输出':'按第一张表的分类字段统计各组行数，增加一张汇总表')
onBeforeUnmount(()=>{closed=true;agent.value?.abortRun()})
async function ask(automatic=false){
  if(busy.value||checking.value)return
  const content=automatic===true?layoutPrompt(props.book):question.value.trim()
  if(!content)return
  const a=agent.value
  busy.value=true;failure.value='';proposal.value=null;check.value=null
  base.value=previewKey.value
  try{
    const token=await api.csrf()
    a.headers={[token.headerName]:token.token}
    const [plan,fields]=JSON.parse(base.value)
    a.setState({plan,fields,layout:layoutHints(props.book)})
    a.setMessages(a.messages.slice(-4))
    const id=crypto.randomUUID()
    if(automatic===true)automaticIds.add(id)
    a.addMessage({role:'user',id,content})
    question.value=''
    displayMessages(a.messages)
    showLatest()
    await a.runAgent()
    if(!a.state?.proposal)throw Error('未收到建议')
    let response
    try{response=normalizeProposal(a.state.proposal,plan,fields)}
    catch(e){
      failure.value='建议无法应用。'+e.message
      if(automatic!==true)question.value=content
      return
    }
    columns.value=projectedFields(plan,fields,response)
    oneClick.value=automatic===true
    const resolved=resolveBindingSources(plan,columns.value,response)
    proposal.value=oneClick.value?matchDetailHeaders(props.book,columns.value,plan,resolved):resolved
    displayMessages(a.messages)
    replace.value=props.context.imported&&!!proposal.value.outputs?.length
    await verify()
  }catch(e){
    if(e.status===401)emit('unauthorized',e.message)
    failure.value='助手连接失败。可以继续手动配置，或稍后重试。'
    if(automatic!==true)question.value=content
  }finally{busy.value=false;showLatest()}
}
function accept(){
  if(!check.value||check.value.error||outdated.value||checking.value)return
  emit('apply',patch.value)
  proposal.value=null
}
watch(()=>props.requestId,id=>{
  if(!id||busy.value||checking.value)return
  if(props.context.seed)question.value=props.context.seed
  if(!props.book&&!question.value.trim())return
  const automatic=!question.value.trim()
  if(!automatic&&props.book&&!props.plan.bindings?.length&&!/标注|[A-Z]{1,2}\d+/.test(question.value)&&question.value.length<=1460)question.value+=' 同时为上传的 Excel 模板建议单元格标注。'
  ask(automatic)
},{immediate:true})
</script>
<template>
<aside class="assistant">
  <div class="row"><h2><FlowIcon name="sparkle"/>模板助手</h2><span class="local">本机运行</span><button class="link" @click="emit('close')">收起</button></div>
  <small>发送配置、表头、模板短标签与对话，不发送源表数据行</small>
  <details><summary>长期规则 · 随模板保存</summary><label>每次都要遵守的处理要求
    <textarea v-model="plan.instructions" :disabled="locked" rows="3" placeholder="描述角色、目标和业务约束，随模板保存" maxlength="2000"></textarea>
  </label></details>
  <div ref="thread" class="thread" aria-live="polite">
    <p v-for="m in messages.slice(-6)" :key="m.id" :class="{user:m.role==='user'}">{{m.content}}</p>
    <p v-if="busy&&!proposal">正在对照当前步骤和字段设计方案…</p>
    <p v-if="failure" class="bad">{{failure}}</p>
    <div v-if="pending" class="proposal">
      <h3>建议修改 · 尚未应用</h3>
      <div class="diff" v-if="review.changed.split">
        <b>按 {{proposal.split.input}} · {{proposal.split.field}} 分别生成 Excel</b>
        <p>文件名 {{proposal.split.pattern||'{序号}_{分组}'}}</p>
        <p v-for="(field,name) in proposal.split.keys" :key="name">{{name}} 对应 {{field}}</p>
      </div>
      <template v-for="(label,key) in sections" :key="key">
        <div class="diff" v-for="(s,i) in review.changed[key]" :key="i">
          <b>{{plan[key].some(x=>key==='outputs'?x.sheet===s.sheet:x.name===s.name)?'修改':'新增'}}{{label}} · {{s.name||s.sheet}}</b>
          <p>{{description(s)}}</p>
        </div>
      </template>
      <div class="diff" v-for="(b,i) in visibleMarks" :key="'binding'+i">
        <b>{{b.sheet}} · {{b.cell}}</b>
        <p>{{b.input}} · {{b.field}} → {{modes[b.mode]}}</p>
        <p class="bad" v-if="problem(b)">跳过 · {{problem(b)}}</p>
      </div>
      <p v-for="s in review.removed" :key="s.sheet">移除原输出表 · {{s.sheet}}</p>
      <details v-if="review.kept.length"><summary>沿用原有配置 · {{review.kept.length}} 项</summary>{{review.kept.join('、')}}</details>
      <p v-if="unmarked.length" class="bad">尚无标注的工作表有「{{unmarked.join('」「')}}」。可补充起始格、取值字段或计算方式后再提问。</p>
      <p v-if="outdated">草稿已改变，请重新提问。</p>
      <label v-if="context.imported&&proposal.outputs.length" class="replace"><input type="checkbox" v-model="replace" :disabled="checking||outdated" @change="verify">仅保留建议中的输出表</label>
      <div v-if="!outdated" class="check">
        <p v-if="checking">正在用你的文件试跑…</p>
        <template v-else-if="check?.error">
          <p class="bad">试跑未通过 · {{check.error}}。当前方案未变。</p>
          <button class="link" @click="question=messages.filter(m=>m.role==='user').at(-1)?.content||''">重新编辑上次要求</button>
        </template>
        <template v-else-if="check">
          <b>试跑通过{{check.filled?' · 已验证版式填充':''}}</b>
          <div v-if="check.files">共 {{check.files}} 份文件 · 已预览第一份</div>
          <template v-if="!check.files||!check.filled">
            <div v-for="o in check.outputs" :key="o.sheet">{{o.sheet}}　{{check.files?'':o.before==null?'新增':o.before+' →'}} {{o.rows}} 行</div>
          </template>
        </template>
      </div>
      <dialog ref="candidate" class="candidate">
        <div class="row"><h2>建议结果 · 尚未应用</h2><button @click="candidate.close()">返回核对</button></div>
        <WorkbookPreview v-if="check?.workbook&&!outdated" :result="check.workbook"/>
      </dialog>
      <div class="review-actions">
        <button v-if="check?.workbook&&!outdated" @click="candidate.showModal()">预览建议结果</button>
        <button class="primary" :disabled="busy||locked||checking||outdated||!canApply||!check||!!check.error" @click="accept">应用并试算</button>
        <button class="link" :disabled="checking" @click="proposal=null">忽略</button>
      </div>
    </div>
  </div>
  <button v-if="!messages.length" class="prompt" @click="question=suggestion">{{suggestion}}</button>
  <form @submit.prevent="ask()">
    <textarea aria-label="给模板助手的要求" v-model="question" maxlength="1500" rows="3" placeholder="想合并哪些表，如何计算，输出什么？" @keydown.ctrl.enter.prevent="ask()"></textarea>
    <div class="composer-foot">
      <small>Ctrl+Enter 发送</small>
      <button class="primary" :disabled="busy||locked||checking||!question.trim()">发送要求</button>
    </div>
  </form>
</aside>
</template>
<style scoped>
.assistant{
  min-width:0;padding:16px;display:flex;flex-direction:column;gap:12px;
  border-left:var(--edge);border-radius:0 0 12px;background:#fbfdfc;overflow-wrap:anywhere
}
.row,.row h2,.review-actions,.assistant .replace{display:flex;align-items:center;gap:8px}
.row button{margin-left:auto}
.row h2 svg{color:var(--green)}
.local{font-size:11px;font-weight:550;color:var(--green);background:var(--soft);border-radius:99px;padding:2px 7px}
.assistant details{margin:0;font-size:12px;color:var(--secondary)}
.assistant>details{background:#f4f7f5;border-radius:8px;padding:8px 10px}
.assistant summary{font-weight:550}
.assistant details label{margin-top:8px}
.assistant .replace{font-size:12px;margin-top:8px}
label,form{display:grid;gap:6px}
textarea{resize:vertical;padding:9px;border:1px solid var(--border-input);border-radius:6px;font:inherit;width:100%;min-width:0;color:var(--ink)}
.thread{flex:1;min-height:120px;max-height:min(60vh,680px);overflow:auto;padding:2px 3px 10px}
.thread:empty{min-height:0}
.thread p{white-space:pre-wrap}
.thread>p{margin:0 18px 10px 0;background:#f2f5f4;border-radius:12px 12px 12px 3px;padding:9px 12px;width:fit-content}
.thread>p.user{margin:0 0 10px auto;max-width:calc(100% - 18px);background:#0f6b48;color:white;border-radius:12px 12px 3px 12px}
.proposal{background:white;border:1px solid var(--accent-border);border-radius:10px;padding:13px;box-shadow:0 4px 12px rgba(15,107,72,.06);font-size:12px}
.proposal h3{margin:0 0 10px;color:var(--green)}
.diff{border-top:var(--edge);padding:8px 0}
.diff p{color:var(--secondary);margin-top:3px}
.proposal>p,.proposal details{margin:6px 0}
.check{margin:12px 0;padding:8px 10px;border-radius:7px;background:#edf9f2;color:#125e43}
.check:has(.bad),.thread>p.bad{background:#fff3ed}
.review-actions{flex-wrap:wrap;gap:5px}
.review-actions button{height:31px;padding:0 7px;font-size:12px}
.assistant .prompt{font-size:12px;height:auto;text-align:left;padding:9px 12px;line-height:1.7;white-space:normal;color:var(--green);border-color:var(--accent-border);border-radius:9px}
.assistant form{border:1px solid #cfd9d4;border-radius:10px;background:white;padding:8px;transition:border-color .14s,box-shadow .14s}
.assistant form:focus-within{border-color:var(--green);box-shadow:0 0 0 3px rgba(15,107,72,.11)}
.assistant form textarea,.assistant form textarea:focus{border:0;padding:3px 4px;box-shadow:none;outline:none;resize:none}
.composer-foot{display:flex;align-items:center;justify-content:space-between;gap:8px;padding-top:4px}
.composer-foot small{font-size:11px;color:var(--muted)}
.assistant form button{height:30px;padding:0 12px;font-size:12px}
.thread .bad{color:#a3381c}
.candidate{margin:auto;width:min(960px,93vw);max-height:92vh;padding:18px;border:0;border-radius:12px;box-shadow:0 18px 60px rgba(16,32,25,.2);color:var(--ink)}
.candidate .row{padding-bottom:12px;border-bottom:var(--edge);margin-bottom:14px}
.candidate::backdrop{background:#10271c66;backdrop-filter:blur(3px)}
@media(min-width:1051px){
  .assistant{position:sticky;top:46px;max-height:calc(100vh - 60px);overflow-y:auto}
}
</style>
