<script setup>
import {inject,computed,ref,onMounted,onBeforeUnmount,watch,nextTick} from 'vue'
import {useAgent} from '@copilotkit/vue/v2'
import FlowIcon from './FlowIcon.vue'
import WorkbookPreview from './WorkbookPreview.vue'
import {api} from './api.js'
import {nextRepair,healSummary,chatMessages,readChat,saveChat,sections,description,reviewChanges,clone,modes,layoutHints,layoutPrompt,projectedFields,suggestionProblem,matchDetailHeaders,resolveBindingSources,normalizeProposal,formatClarificationReply} from './flow.js'
const isAdmin=inject('isAdmin',false)
const props=defineProps({context:Object,book:Object,requestId:Number,plan:Object,fields:Object,locked:Boolean})
const emit=defineEmits(['apply','close','unauthorized'])
const models=ref([]),modelId=ref(null)
let loading
function loadModels(){
  return loading??=api.models().then(list=>{
    models.value=list
    modelId.value=(list.find(m=>m.isDefault)||list[0])?.id||null
  }).catch(e=>{failure.value=e.message;loading=null})
}
onMounted(loadModels)
const {agent}=useAgent({agentId:'designer'})
const question=ref(''),busy=ref(false),failure=ref(''),proposal=ref(null),base=ref(''),messages=ref([])
// Keep the agent history intact, including the exact coordinates it needs for follow-ups.
const automaticIds=new Set()
function displayMessages(history){
  messages.value=chatMessages(history).map(m=>automaticIds.has(m.id)
    ? {...m,content:'请结合当前数据源与 Excel 模板，自动建议单元格标注与加工配置。'}
    : m)
}
const marks=computed(()=>proposal.value?.bindings||[])
const columns=ref({}),oneClick=ref(false)
const check=ref(null),checking=ref(false),replace=ref(false)
const thread=ref(null),candidate=ref(null)
const understood=ref([]),clarification=ref(null),answers=ref({})
const healHistory=ref([]),phase=ref(''),elapsed=ref(0)
const healing=computed(()=>busy.value&&healHistory.value.length>0)
const progress=computed(()=>{
  if(checking.value)return '正在用你的文件试跑校验…'
  if(healing.value){
    const {error,attempt}=healHistory.value.at(-1)
    return '试跑发现问题（'+error.slice(0,36)+'），助手正在自动修正（第 '+attempt+' / 2 次）…'
  }
  return (phase.value||'正在分析表头与模板')+'…'
})
let closed=false
const restored=readChat(props.context.chatKey)
if(restored){
  messages.value=restored.messages
  understood.value=restored.understood
  clarification.value=restored.clarification
  answers.value=restored.answers
  agent.value.setMessages(clone(messages.value))
  onMounted(()=>showLatest())
}
watch([messages,understood,clarification,answers],()=>{
  if(closed)return
  saveChat(props.context.chatKey,messages.value.length||understood.value.length||clarification.value?
    {messages:messages.value,understood:understood.value,clarification:clarification.value,answers:answers.value}:null)
},{deep:true})
function clearChat(){
  agent.value.setMessages([])
  agent.value.setState({})
  automaticIds.clear()
  messages.value=[];understood.value=[];healHistory.value=[]
  answers.value={};clarification.value=null;proposal.value=null;check.value=null
  question.value='';failure.value=''
  saveChat(props.context.chatKey,null)
}
const reply=computed(()=>formatClarificationReply(clarification.value?.questions||[],answers.value))
function toggleOption(q,option){
  const answer=answers.value[q.id]
  if(answer.selected.includes(option))answer.selected=answer.selected.filter(v=>v!==option)
  else answer.selected=q.multi?[...answer.selected,option]:[option]
}
const hasUnpickedRecommended=computed(()=>(clarification.value?.questions||[]).some(q=>{
  const a=answers.value[q.id]
  return q.options?.length>1&&a&&!a.selected.length&&!a.custom.trim()
}))
function pickRecommended(){
  for(const q of clarification.value?.questions||[]){
    const a=answers.value[q.id]
    if(q.options?.length&&a&&!a.selected.length&&!a.custom.trim())a.selected=[q.options[0]]
  }
}
function submitAnswers(forcePropose=false){
  const overrideContent=[reply.value,forcePropose?'请按当前已确认口径直接生成完整方案。':''].filter(Boolean).join('\n')
  ask(false,{forcePropose,overrideContent})
}
async function showLatest(){
  await nextTick()
  if(!thread.value)return
  const card=!busy.value&&thread.value.querySelector('.clarify-card')
  const bottom=thread.value.scrollHeight-thread.value.clientHeight
  thread.value.scrollTop=card?Math.min(bottom,card.offsetTop-4):bottom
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
async function verify(){
  check.value=null
  if(!canApply.value||outdated.value||closed)return
  checking.value=true
  try{check.value=await props.context.preview(patch.value)}
  catch(e){
    if(e.status===401)emit('unauthorized',e.message)
    check.value={error:e.message,transport:true}
  }finally{checking.value=false;showLatest()}
}
const suggestion=computed(()=>props.book?'根据模板表头和当前数据源，帮我配置加工步骤并自动标注空白明细行和合计。':props.fields['计算未收款']?'增加一张未收款大于 0 的清单，保留原来的输出':'按第一张表的分类字段统计各组行数，增加一张汇总表')
let timer
watch(()=>busy.value||checking.value,active=>{
  clearInterval(timer)
  elapsed.value=0
  if(active){
    const start=Date.now()
    timer=setInterval(()=>{elapsed.value=Math.floor((Date.now()-start)/1000)},1000)
  }
})
onBeforeUnmount(()=>{closed=true;clearInterval(timer);agent.value?.abortRun()})
async function ask(automatic=false,{forcePropose=false,overrideContent=''}={}){
  if(busy.value||checking.value)return
  const content=automatic===true?layoutPrompt(props.book):overrideContent||question.value.trim()
  if(!content)return
  if(content.length>2500){failure.value='回答超过 2500 字，请分次提交。';return}
  const a=agent.value
  busy.value=true;failure.value='';proposal.value=null;check.value=null;phase.value='';healHistory.value=[];replace.value=false
  base.value=previewKey.value
  try{
    await loadModels()
    const token=await api.csrf()
    a.headers={[token.headerName]:token.token}
    const [plan,fields]=JSON.parse(base.value)
    if(closed||outdated.value)return
    const history=a.messages.slice(-16)
    // The AG-UI text event only contains the introduction. Keep the questions for free-form replies.
    if(clarification.value?.questions.length&&history.at(-1)?.role==='assistant'){
      const prompts=clarification.value.questions.map((q,i)=>(i+1)+'. '+q.question+' '+(q.options||[]).join(' / '))
      history[history.length-1]={...history.at(-1),content:[clarification.value.message,...prompts].join('\n')}
    }
    a.setMessages(history)
    const id=crypto.randomUUID()
    if(automatic===true)automaticIds.add(id)
    a.addMessage({role:'user',id,content})
    if(!overrideContent)question.value=''
    displayMessages(a.messages)
    showLatest()
    const conversation=clone(a.messages)
    let repair
    while(!closed&&!outdated.value){
      // Replay the same user turn for repairs. Only the final assistant reply enters chat history.
      a.setMessages(clone(conversation))
      a.setState({plan,fields,fieldEnums:props.context.fieldEnums,modelId:modelId.value,layout:layoutHints(props.book),
        confirmed:[...understood.value],forcePropose:forcePropose||!!repair,repair})
      await a.runAgent({}, {onStateChanged:({state})=>{
        if(state?.progress?.phase)phase.value=state.progress.phase
      }})
      if(closed)return
      if(outdated.value){failure.value='草稿已改变，请重新提问。';return}
      const res=a.state?.proposal
      if(!res)throw Error('未收到建议')
      if(!repair&&Array.isArray(res.understood)&&res.understood.length)understood.value=res.understood
      clarification.value=null
      answers.value={}
      const hasPatch=res.split||[...Object.keys(sections),'bindings'].some(k=>res[k]?.length)
      if(res.mode==='clarify'||!hasPatch){
        if(repair){
          check.value={error:res.message||repair.error}
          replace.value=false
          proposal.value={}
        }else if(res.questions?.length){
          clarification.value={message:res.message,questions:res.questions}
          answers.value=Object.fromEntries(res.questions.map(q=>[q.id,{selected:[],custom:''}]))
        }else if(res.mode==='clarify')clarification.value={message:res.message,questions:[]}
        displayMessages(a.messages)
        return
      }
      try{
        const response=normalizeProposal(res,plan,fields)
        columns.value=projectedFields(plan,fields,response)
        oneClick.value=automatic===true
        const resolved=resolveBindingSources(plan,columns.value,response)
        proposal.value=oneClick.value?matchDetailHeaders(props.book,columns.value,plan,resolved):resolved
        replace.value=props.context.imported&&!!proposal.value.outputs?.length
        await verify()
      }catch(e){
        proposal.value={}
        replace.value=false
        check.value={error:e.message}
      }
      const next=nextRepair(healHistory.value,check.value?.error,outdated.value,closed||check.value?.transport)
      if(!next){
        if(!closed)displayMessages(a.messages)
        break
      }
      healHistory.value.push(next)
      // A proposal that changes a source header could turn a customer row into apparent column names.
      // In that case keep the original, already inspected schema.
      const available=res.sources?.length?fields:check.value.availableColumns||fields
      repair=clone({...next,failedProposal:res,availableColumns:available})
      proposal.value=null;check.value=null
      await showLatest()
    }
  }catch(e){
    if(e.status===401)emit('unauthorized',e.message)
    if(healHistory.value.length){proposal.value={};replace.value=false;check.value={error:healHistory.value.at(-1).error}}
    failure.value='助手连接失败。可以继续手动配置，或稍后重试。'
    if(automatic!==true&&!overrideContent)question.value=content
  }finally{busy.value=false;showLatest()}
}
function accept(){
  if(!check.value||check.value.error||outdated.value||checking.value)return
  emit('apply',{...patch.value,instructions:understood.value.join('；')})
  proposal.value=null
}
watch(()=>props.requestId,id=>{
  if(!id||busy.value||checking.value)return
  if(props.context.seed)question.value=props.context.seed
  if(!props.book&&!question.value.trim())return
  const automatic=!question.value.trim()
  ask(automatic)
},{immediate:true})
</script>
<template>
<aside class="assistant">
  <div class="row"><h2><FlowIcon name="sparkle"/>模板助手</h2><button class="link clear" :disabled="busy||checking" @click="clearChat">清空对话</button><button class="link" @click="emit('close')">收起</button></div>
  <div class="row model">
    <select v-if="models.length>1" aria-label="当前模型" v-model="modelId" :disabled="busy"><option v-for="m in models" :key="m.id" :value="m.id">{{m.name}}</option></select>
    <span class="local" v-else>{{models[0]?.name||'本机 Ollama'}}</span>
    <a v-if="isAdmin" href="#settings">模型设置</a>
  </div>
  <small>发送配置、表头、模板短标签与对话，不发送源表数据行</small>
  <details><summary>长期规则 · 随模板保存</summary><label>每次都要遵守的处理要求
    <textarea v-model="plan.instructions" :disabled="locked" rows="3" placeholder="描述角色、目标和业务约束，随模板保存" maxlength="2000"></textarea>
  </label></details>
  <div ref="thread" class="thread" aria-live="polite">
    <p v-for="m in messages.slice(-16)" :key="m.id" :class="{user:m.role==='user'}">{{m.content}}</p>

    <p v-if="failure" class="bad">{{failure}}</p>
    <details v-if="understood.length" class="confirmed" open>
      <summary>已确认口径（{{understood.length}} 项）</summary>
      <ul>
        <li v-for="(rule,i) in understood" :key="i">
          <span>{{rule}}</span>
          <button class="link" aria-label="移除此口径" :disabled="busy||checking" @click="understood.splice(i,1)">×</button>
        </li>
      </ul>
    </details>
    <div v-if="clarification?.questions.length" class="clarify-card">
      <div class="clarify-head">
        <b class="clarify-title">请确认关键口径 · {{clarification.questions.length}} 项</b>
        <button v-if="hasUnpickedRecommended" type="button" class="link rec-all" :disabled="busy||checking" @click="pickRecommended">采纳全部推荐</button>
      </div>
      <div class="clarify-question" v-for="(q,idx) in clarification.questions" :key="q.id" role="group" :aria-label="q.question">
        <b>{{idx+1}}. {{q.question}}</b> <small v-if="q.multi">（可多选）</small>
        <div class="options" v-if="q.options?.length">
          <button v-for="(option,i) in q.options" :key="i" class="opt-chip" :disabled="busy||checking"
            :aria-pressed="answers[q.id].selected.includes(option)" @click="toggleOption(q,option)"><span v-if="answers[q.id].selected.includes(option)" class="opt-check" aria-hidden="true">✓</span><span>{{option}}</span><em v-if="i===0&&q.options.length>1&&!/推荐|建议/.test(option)" class="rec-tag" aria-hidden="true">推荐</em></button>
        </div>
        <input v-model="answers[q.id].custom" maxlength="2500" :disabled="busy||checking" placeholder="或补充其他说明…" :aria-label="'补充说明 '+(idx+1)">
      </div>
      <div class="review-actions">
        <button class="primary" :disabled="busy||checking||!reply" @click="submitAnswers()">提交回答</button>
        <button :disabled="busy||checking" @click="submitAnswers(true)">按当前理解直接生成方案</button>
      </div>
    </div>
    <button v-else-if="clarification" :disabled="busy||checking" @click="submitAnswers(true)">按当前理解直接生成方案</button>
    <div v-if="!busy&&proposal&&(pending||check?.error)" class="proposal">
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
      <label v-if="context.imported&&proposal.outputs?.length" class="replace"><input type="checkbox" v-model="replace" :disabled="checking||outdated" @change="verify">仅保留建议中的输出表</label>
      <div v-if="!outdated&&!checking" class="check">
        <details class="heals" v-if="healHistory.length">
          <summary>{{healSummary(healHistory,!!check?.error)}}</summary>
          <p v-for="entry in healHistory" :key="entry.attempt">第 {{entry.attempt}} 次 · {{entry.error}}</p>
        </details>
        <template v-if="check?.error">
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
    <div v-if="busy||checking" class="live" role="status">
      <span>{{progress}}</span><time>已用时 {{elapsed}}s</time>
    </div>
  </div>
  <button v-if="!messages.length" class="prompt" @click="question=suggestion">{{suggestion}}</button>
  <form @submit.prevent="ask()">
    <textarea aria-label="给模板助手的要求" v-model="question" maxlength="2500" rows="3" placeholder="想合并哪些表，如何计算，输出什么？" @keydown.ctrl.enter.prevent="ask()"></textarea>
    <div class="composer-foot">
      <small>Ctrl+Enter 发送</small>
      <button class="primary" :disabled="busy||locked||checking||!question.trim()">发送要求</button>
    </div>
  </form>
</aside>
</template>
<style scoped>
.model select,.model span{min-width:0;max-width:75%;height:30px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.model a{white-space:nowrap;color:var(--green);font-size:12px}
.assistant{
  min-width:0;padding:16px;display:flex;flex-direction:column;gap:12px;
  border-left:var(--edge);border-radius:0 0 12px;background:#fbfdfc;overflow-wrap:anywhere
}
.row,.row h2,.review-actions,.assistant .replace{display:flex;align-items:center;gap:8px}
.row button{margin-left:auto}
.row .clear+button{margin-left:0}
.row .clear{font-size:12px;color:var(--secondary)}
.live{display:flex;align-items:center;gap:8px;padding:10px;background:var(--soft);border-radius:8px;font-size:12px;color:#0f6b48}
.live::before{content:"";flex:none;width:7px;height:7px;border-radius:50%;background:currentColor;animation:pulse 1.6s ease-in-out infinite}
.live time{flex:none;margin-left:auto;font-variant-numeric:tabular-nums}
@keyframes pulse{50%{opacity:.35}}
@media(prefers-reduced-motion:reduce){.live::before{animation:none}}
.assistant .heals{color:inherit;margin:0 0 6px}
.heals summary{cursor:pointer}
.heals p{margin:4px 0}
.row h2 svg{color:var(--green)}
.local{font-size:11px;font-weight:550;color:var(--green);background:var(--soft);border-radius:99px;padding:2px 7px}
.assistant details{margin:0;font-size:12px;color:var(--secondary)}
.assistant>details{background:#f4f7f5;border-radius:8px;padding:8px 10px}
.assistant summary{font-weight:550}
.assistant details label{margin-top:8px}
.assistant .replace{font-size:12px;margin-top:8px}
label,form{display:grid;gap:6px}
textarea{resize:vertical;padding:9px;border:1px solid var(--border-input);border-radius:6px;font:inherit;width:100%;min-width:0;color:var(--ink)}
.thread{position:relative;flex:1;min-height:120px;max-height:min(60vh,680px);overflow:auto;padding:2px 3px 10px}
.thread:empty{min-height:0}
.thread p{white-space:pre-wrap}
.thread>p{margin:0 18px 10px 0;background:#f2f5f4;border-radius:12px 12px 12px 3px;padding:9px 12px;width:fit-content}
.thread>p.user{margin:0 0 10px auto;max-width:calc(100% - 18px);background:#0f6b48;color:white;border-radius:12px 12px 3px 12px}
.thread .confirmed{background:#f2faf5;border:1px solid #cde4d7;border-radius:9px;margin:0 0 10px;padding:9px 11px}
.confirmed summary{color:var(--green)}
.confirmed ul{margin:6px 0 0;padding:0}
.confirmed li{display:flex;gap:6px;align-items:baseline;line-height:1.6}
.confirmed li+li{margin-top:4px}
.confirmed li button.link{margin-left:auto;padding:0;width:24px;height:24px;flex:none;font-size:16px}
.clarify-card{background:white;border:1px solid #d5e5dc;border-radius:10px;padding:13px;box-shadow:0 4px 12px rgba(15,107,72,.06)}
.clarify-head{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
.clarify-title{display:inline-block;padding:3px 8px;background:var(--soft);color:var(--green);font-size:12px;border-radius:99px}
.rec-all{font-size:12px;font-weight:600;color:var(--green)}
.clarify-question{margin:12px 0;font-size:13px;line-height:1.6}
.clarify-question small{color:var(--secondary)}
.options{display:flex;flex-wrap:wrap;gap:6px;margin-top:7px}
.options button.opt-chip{display:inline-flex;align-items:center;gap:6px;flex-wrap:wrap;height:auto;min-height:32px;padding:5px 9px;font-size:12px;text-align:left;white-space:normal;overflow-wrap:anywhere}
.options .opt-chip .opt-check{font-weight:700;color:var(--green)}
.options .opt-chip .rec-tag{display:inline-block;padding:1px 6px;border-radius:99px;background:#e4f5ec;color:var(--green);font-style:normal;font-size:11px;font-weight:600;line-height:1.4;white-space:nowrap}
.options .opt-chip[aria-pressed=true]{background:var(--soft);border-color:var(--green);color:var(--green);font-weight:600}
.options .opt-chip[aria-pressed=true] .rec-tag{background:var(--green);color:white}
.clarify-question input{display:block;margin-top:7px;width:100%;min-width:0;height:32px;border:1px solid var(--border-input);padding:0 9px;border-radius:6px;font-size:12px}
.clarify-card .review-actions{border-top:var(--edge);padding-top:12px}
.clarify-card .review-actions button{height:34px;flex:auto}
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
.candidate :deep(.viewport){height:min(68vh,620px);max-height:none;min-height:0}
.candidate .row{padding-bottom:12px;border-bottom:var(--edge);margin-bottom:14px}
.candidate::backdrop{background:#10271c66;backdrop-filter:blur(3px)}
@media(min-width:1051px){
  .assistant{position:sticky;top:46px;max-height:calc(100vh - 60px);overflow-y:auto}
}
</style>
