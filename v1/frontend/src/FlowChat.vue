<script setup>
import MaskingRules from './MaskingRules.vue'
import DecisionHistory from './DecisionHistory.vue'
import {captureDecision,displayThread,retainedDecisions} from './decisionHistory.js'
import {requirementHint,excelSkillReport,retryAction,answerSupplement,composerEnter,genericDesignGoal,remainingQuestions,answered,answerRules,decisionTurn,canRecommend,pendingReview,applyReview,combineRules,instructionText,explicitCells,explicitOutputs,namedCells} from './designConversation.js'
import {assistantError,referenceProblem,requestHistory,traceLine,traceSummary,trialMessage} from './agentWorkspace.js'
import {inject,computed,ref,onMounted,onBeforeUnmount,watch,nextTick} from 'vue'
import FlowIcon from './FlowIcon.vue'
import AssistantRules from './AssistantRules.vue'
import TrialReport from './TrialReport.vue'
import {needsTrialReview} from './trialReport.js'
import ProposalImpact from './ProposalImpact.vue'
import {calculationPlan,executionKey,effectiveRules,changeSet,targetOf,titleFor,sameTarget,protectedConflict,reviewRoute,impact} from './assistantReview.js'
import WorkbookPreview from './WorkbookPreview.vue'
import {api} from './api.js'
import {nextRepair,healSummary,chatMessages,readChat,saveChat,sections,description,reviewChanges,applyProposal,cumulativeProposal,hasEdits,clone,modes,layoutHints,layoutPrompt,projectedFields,suggestionProblem,resolveBindingSources,normalizeProposal,formatClarificationReply} from './flow.js'
const trace=ref([]),referenceInput=ref(null)
function selectReference(file){
  failure.value=referenceProblem(file)
  if(file&&!failure.value)props.context.setReferenceFile(file)
}
const isAdmin=inject('isAdmin',false)
const props=defineProps({context:Object,book:Object,requestId:Number,plan:Object,fields:Object,locked:Boolean,agent:Object,preparing:Boolean})
const emit=defineEmits(['apply','close','unauthorized'])
const models=ref([]),modelId=ref(null)
const unavailable=computed(()=>!!modelId.value&&!models.value.some(m=>m.id===modelId.value))
const unavailableHint='上次选择的模型已不可用，请先选择模型再发送。'
let loading
const loaded=ref(false)
function loadModels(){
  if(loading)return loading
  const request=api.models().then(list=>{
    if(closed||loading!==request)return false
    loaded.value=true
    models.value=list
    const previous=props.context.chatModelId||restored?.modelId
    modelId.value=previous||(list.find(m=>m.isDefault)||list[0])?.id||null
    if(unavailable.value)failure.value=unavailableHint
    return true
  }).catch(e=>{
    if(!closed&&loading===request){
      if(e.status===401)emit('unauthorized',e.message)
      failure.value=e.message;loading=null
    }
    return false
  })
  return loading=request
}
onMounted(loadModels)
const agent=props.agent
const question=ref(''),busy=ref(false),failure=ref(''),proposal=ref(null),base=ref(''),messages=ref([])
// New designs send coordinates as evidence, separately from the user's requirements.
const automaticGoal='请结合当前数据源与 Excel 模板，自动建议单元格标注与加工配置。'
const processLabels={direct:'直接取值',subset:'筛选或排序，保留原字段',independent:'各表独立筛选或逐行计算',rows:'逐行加工，保留明细粒度',reshape:'重新分组或调整明细粒度'}
const automaticIds=new Set()
const committed=ref([])
function displayMessages(history,commit=false){
  messages.value=chatMessages(history).map(m=>automaticIds.has(m.id)
    ? {...m,content:automaticGoal}
    : m)
  if(commit){
    committed.value=messages.value
    agent.setMessages(clone(history))
  }
}
const marks=computed(()=>proposal.value?.bindings||[])
const columns=ref({}),oneClick=ref(false)
const check=ref(null),checking=ref(false),replace=ref(false)
const thread=ref(null),candidate=ref(null)
const tab=ref('chat'),mode=ref('auto'),advanced=ref(null),route=ref(null),onlyEdit=ref(null)
const pythonAnalysis=ref(false)
const supportsAnalysis=id=>!!models.value.find(m=>m.id===id)?.pythonAnalysis
const analysisModel=computed(()=>busy.value&&route.value?route.value.modelId:
  mode.value==='deep'&&advanced.value?advanced.value:modelId.value)
const analysisAvailable=computed(()=>supportsAnalysis(analysisModel.value)||
  (!busy.value&&mode.value==='auto'&&supportsAnalysis(advanced.value)))
const analysisHint=computed(()=>{
  if(!loaded.value)return '正在读取模型配置…'
  if(!analysisAvailable.value)return models.value.find(m=>m.id===analysisModel.value)?.allowSampleRows
    ?'核算服务暂不可用':'当前模型未授权，请切换模型或联系管理员。'
  const partial=!busy.value&&mode.value==='auto'&&advanced.value&&supportsAnalysis(modelId.value)!==supportsAnalysis(advanced.value)
  return (partial?'仅授权模型执行。':'')+'沙箱读取全表，仅替换脱敏词。模型可见核算数值。'
})
const sampleAccess=computed(()=>{
  const allowed=id=>!!models.value.find(m=>m.id===id)?.allowSampleRows
  if(busy.value&&route.value)return allowed(route.value.modelId)
  return allowed(mode.value==='deep'&&advanced.value?advanced.value:modelId.value)
})
const settings=computed(()=>props.plan.assistantRules||{})
const savedNotes=computed(()=>Array.isArray(settings.value.notes)?settings.value.notes.filter(n=>typeof n==='string').slice(-20):[])
const understood=ref([...savedNotes.value]),clarification=ref(null),answers=ref({})
const decisionTurns=ref([])
const transcript=computed(()=>displayThread(messages.value,decisionTurns.value,clarification.value))
const failedAttempt=ref(null),composer=ref(null),editingSupplement=ref(false)
const replyFailed=computed(()=>failedAttempt.value?.modelReply&&!failure.value)
const retry=computed(()=>editingSupplement.value?'':retryAction(failedAttempt.value,question.value,clarification.value))
function retryLast(){
  if(!retry.value||props.locked||busy.value||checking.value||unavailable.value)return
  if(retry.value==='answers')submitAnswers()
  else ask(retry.value==='automatic',{manualRetry:failedAttempt.value.typed})
}
function editLast(){
  if(question.value||busy.value||checking.value||!failedAttempt.value?.typed)return
  editingSupplement.value=true
  question.value=failedAttempt.value.typed
  composer.value?.focus()
}
function onComposerKey(event){
  if(!composerEnter(event))return
  event.preventDefault()
  if(event.repeat||props.locked||checking.value)return
  if(busy.value){if(background.value)appendNote();return}
  if(question.value.trim()||clarification.value)ask()
}
const usage=ref(null)
const background=ref(props.context.pendingChat?.background||null)
const noteStatus=ref('')
const paused=ref(props.context.pendingChat?.paused||null)
function keepProgress(task,result){
  paused.value={...task,checkpoint:result.resume,reason:result.state?.proposal?.pauseReason}
  background.value=null
}
function continueTask(){
  const task=paused.value
  if(task)ask(task.automatic,{manualRetry:task.typed,continuation:task})
}
async function appendNote(){
  const task=background.value,text=question.value.trim()
  if(!task||!text)return
  try{
    await api.addAssistantNote(props.context.code,task.id,text)
    if(task!==background.value)return
    task.notes.push(text)
    if(question.value.trim()===text)question.value=''
    noteStatus.value='补充要求已排队，将在下一次模型调用时读取。'
  }catch(e){failure.value=e.message}
}
const phases=ref([]),healHistory=ref([]),phase=ref(''),elapsed=ref(0),waiting=ref(false)
const healing=computed(()=>busy.value&&healHistory.value.length>0)
const progress=computed(()=>{
  if(checking.value)return '正在用你的文件试跑校验…'
  if(healing.value){
    const {error,attempt}=healHistory.value.at(-1)
    return '试跑发现问题（'+trialMessage(error).slice(0,36)+'），助手正在自动修正（第 '+attempt+' / 2 次）…'
  }
  const latest=trace.value.at(-1)
  if(latest?.status==='running')return latest.title+'…'
  if(latest?.tool==='reflect'||latest?.tool==='backtrack')return (phase.value||latest.title)+'…'
  if(phase.value.includes('空白行'))return phase.value+'…'
  if(['test_plan','dry_run_steps'].includes(latest?.tool)&&latest.status==='error')
    return '试算发现问题，助手正在自动修正…'
  return (phase.value||'正在分析表头与模板')+'…'
})
let closed=false,activeRun
const restored=readChat(props.context.chatKey)
if(restored){
  committed.value=messages.value=restored.messages
  decisionTurns.value=restored.decisions||[]
  understood.value=combineRules(savedNotes.value,restored.understood)
  clarification.value=restored.clarification
  answers.value=restored.answers
  agent.setMessages(clone(committed.value))
  const supplement=clarification.value?.supplement
  if(typeof supplement==='string'){
    // The submitted reply belongs in the transcript, not in the input or
    // committed model history. It can still be edited or retried on reopen.
    failedAttempt.value={automatic:false,typed:supplement}
    const previous=clarification.value.submittedReply||supplement
    if(previous){
      const id=clarification.value.submittedId||crypto.randomUUID()
      clarification.value.submittedId=id
      messages.value=[...committed.value,{role:'user',content:previous,id}]
    }
  }
  onMounted(()=>showLatest())
}
watch([messages,committed,understood,clarification,answers,modelId,decisionTurns],()=>{
  if(closed||!messages.value.length&&!understood.value.length&&!clarification.value)return
  // Remember the selected model even if the very first turn failed.
  saveChat(props.context.chatKey,{messages:committed.value,understood:understood.value,clarification:clarification.value,
    answers:answers.value,modelId:modelId.value,decisions:decisionTurns.value})
},{deep:true})
function clearChat(){
  background.value=null;paused.value=null;noteStatus.value=''
  agent.setMessages([])
  agent.setState({})
  automaticIds.clear()
  decisionTurns.value=[]
  verified.value=null
  failedAttempt.value=null
  editingSupplement.value=false
  trace.value=[]
  committed.value=messages.value=[];understood.value=[...savedNotes.value];healHistory.value=[]
  usage.value=null;phases.value=[];onlyEdit.value=null;route.value=null;tab.value='chat';clearInspection()
  answers.value={};clarification.value=null;proposal.value=null;check.value=null
  question.value='';failure.value=''
  saveChat(props.context.chatKey,null)
}
watch(()=>props.plan,()=>{understood.value=[...savedNotes.value]},{flush:'post'})
const checkpointProgressText=computed(()=>{
  const card=clarification.value
  const count=card?.design?.stages?.length||card?.checkpoint?.edits?.steps?.length||0
  return count?`前序 ${count} 步进度`:'当前设计进度'
})
const reply=computed(()=>formatClarificationReply(clarification.value?.questions||[],answers.value))
const unanswered=computed(()=>(clarification.value?.questions||[]).filter(q=>!answered(answers.value[q.id])))
function toggleOption(q,option){
  const answer=answers.value[q.id]
  if(answer.selected.includes(option))answer.selected=answer.selected.filter(v=>v!==option)
  else answer.selected=q.multi?[...answer.selected,option]:[option]
  if(q.localEvidence&&clarification.value?.submittedReply){
    clarification.value.groupChoice=answer.selected[0]
    if(answer.selected.length)answer.custom=''
  }
}
const splitIssue=computed(()=>check.value?.error&&proposal.value?.splitIssue)
const splitSource=computed(()=>props.plan.sources?.[splitIssue.value?.source-1]?.name)
const groupIssue=computed(()=>{
  if(splitIssue.value)return null
  const issue=proposal.value?.design?.groupingIssue
  if(!check.value?.error||!issue?.options?.length)return null
  const q=clarification.value?.questions.find(q=>q.localEvidence&&q.question===issue.question)
  if(!q||!issue.options.every(option=>q.options.includes(option)))return null
  return {id:q.id,options:issue.options,recommendedOption:issue.recommendedOption,reason:issue.reason}
})
const unchangedReply=computed(()=>(groupIssue.value||splitIssue.value&&(!proposal.value.splitAttempt||proposal.value.splitAttempt.key===answerKey()))&&clarification.value&&!question.value.trim()&&!editingSupplement.value&&
  [reply.value,clarification.value.supplement].filter(Boolean).join('\n')===clarification.value.submittedReply)
function useGroup(option){
  const issue=groupIssue.value
  if(!issue||!issue.options.includes(option)||busy.value||checking.value||props.locked||outdated.value)return
  answers.value[issue.id]={selected:[option],custom:''}
  clarification.value.groupChoice=option
  submitAnswers()
}
const reviewNotice=ref('')
const canReviewQuestions=computed(()=>!!clarification.value&&props.context.imported&&!props.plan.split&&
  !props.plan.steps?.length&&!props.plan.bindings?.length&&!!props.context.ensureWorkspace&&
  pendingReview(clarification.value.questions,answers.value).some(Boolean))
const recommendations=computed(()=>(clarification.value?.questions||[]).filter(canRecommend))
const openRecommendations=computed(()=>unanswered.value.filter(canRecommend))
const manualQuestions=computed(()=>(clarification.value?.questions||[]).flatMap((q,i)=>
  !canRecommend(q)&&!answered(answers.value[q.id])?[i+1]:[]))
async function pickRecommended(){
  for(const q of openRecommendations.value)answers.value[q.id].selected=[q.recommendedOption]
  await nextTick()
  const target=thread.value?.querySelector('.clarify-question[data-unanswered="true"],.clarify-card .review-actions')
  if(target)thread.value.scrollTop=target.offsetTop-6
}
function submitAnswers(fillDefaults=false){
  if(fillDefaults)pickRecommended()
  if(unanswered.value.length)return
  ask()
}
async function showLatest(){
  await nextTick()
  if(!thread.value)return
  const panel=thread.value
  const target=panel.querySelector('.failure')||panel.querySelector('.split-recovery,.group-recovery,.check .bad')||
    (!busy.value&&!checking.value&&clarification.value&&panel.querySelector('.excel-check,.clarify-card'))
  const bottom=panel.scrollHeight-panel.clientHeight
  panel.scrollTop=target?Math.min(bottom,target.offsetTop-6):bottom
}
watch(failure,value=>{if(value)showLatest()})
const referenceVersion=ref(0)
watch(()=>props.context.referenceFile,()=>{referenceVersion.value++;trace.value=[]})
const previewKey=computed(()=>JSON.stringify([executionKey(props.plan),props.fields,props.context.version,referenceVersion.value]))
// The verified trial and workbook stay in memory. A resumed draft rechecks
// its proposed edits against the restored sources before enabling Apply.
const verified=ref(null)
// Collapsing the sidebar only unmounts the UI. Retain the last trial in this
// editor session, never in web storage or a different project's chat.
const memory=props.context.memory
if(memory?.current?.key===previewKey.value){
  const saved=memory.current
  verified.value=saved.verified
  question.value=saved.question
  onlyEdit.value=saved.onlyEdit
  mode.value=saved.mode||'auto'
  advanced.value=saved.advanced||null
  route.value=saved.route
  if(!clarification.value)failedAttempt.value=saved.failed
  if(saved.splitFailure){
    base.value=previewKey.value
    proposal.value=saved.splitFailure
    check.value={error:saved.splitFailure.splitIssue.message}
    onMounted(()=>showLatest())
  }else if(verified.value&&!clarification.value&&!failedAttempt.value){
    base.value=previewKey.value
    proposal.value=verified.value.proposal
    check.value=verified.value.check
    columns.value=verified.value.columns
    oneClick.value=verified.value.oneClick
    replace.value=verified.value.replace
  }
}else if(props.context.pendingChat){
  const pending=props.context.pendingChat
  question.value=pending.question||''
  mode.value=pending.mode||'auto'
  advanced.value=pending.advanced||null
  if(pending.proposal&&!clarification.value){
    base.value=previewKey.value
    proposal.value=clone(pending.proposal)
    replace.value=!!pending.replace
    oneClick.value=!!pending.oneClick
    columns.value=projectedFields(props.plan,props.fields,proposal.value)
    // Draft conversations mount before trial fields arrive. Rebase the saved
    // proposal once, after that initial trial, never after subsequent edits.
    if(props.preparing){
      watch(()=>props.preparing,()=>{
        if(!proposal.value||closed)return
        base.value=previewKey.value
        columns.value=projectedFields(props.plan,props.fields,proposal.value)
        verify()
      },{once:true,flush:'post'})
    }else onMounted(()=>verify())
  }
}
if(memory)memory.current=null
onBeforeUnmount(()=>{
  if(memory)memory.current={key:previewKey.value,verified:verified.value,question:question.value,
    splitFailure:splitIssue.value&&!outdated.value?proposal.value:null,
    failed:failedAttempt.value,onlyEdit:onlyEdit.value,mode:mode.value,advanced:advanced.value,route:route.value}
})
watch(previewKey,()=>{
  onlyEdit.value=null;clearInspection();usage.value=null;phases.value=[];route.value=null
  verified.value=null
  if(!clarification.value)failedAttempt.value=null
},{flush:'sync'})
function rememberVerified(run){
  verified.value={proposal:proposal.value,check:check.value,columns:columns.value,
    before:run.before||props.plan,previousTrial:run.previousTrial||props.context.current,locks:verified.value?.locks,
    replace:replace.value,oneClick:oneClick.value,plan:applyProposal(props.plan,patch.value),
    history:clone(agent.messages),confirmed:clone(understood.value)}
}
function restoreVerified(){
  const last=verified.value
  if(!last||busy.value||checking.value||outdated.value)return
  proposal.value=last.proposal;check.value=last.check;columns.value=last.columns
  replace.value=last.replace;oneClick.value=last.oneClick
  onlyEdit.value=null;usage.value=null;phases.value=[];route.value=null
  displayMessages(last.history,true)
  understood.value=clone(last.confirmed)
  clarification.value=null;answers.value={};trace.value=[];healHistory.value=[]
  failedAttempt.value=null;editingSupplement.value=false;failure.value=''
  showLatest()
}
function dismiss(){
  clearInspection();onlyEdit.value=null;route.value=null;usage.value=null;phases.value=[]
  if(verified.value&&check.value?.error){restoreVerified();return}
  proposal.value=null;check.value=null
  verified.value=null;failedAttempt.value=null
}
const problem=b=>suggestionProblem(props.book,b,columns.value,marks.value,oneClick.value)
const eligible=computed(()=>marks.value.filter(b=>!problem(b)))
const mappingSummary=computed(()=>{
  if(!props.book)return ''
  const all=applyProposal(props.plan,patch.value).bindings||[]
  const mapped=new Set(all.map(b=>b.sheet))
  const kept=props.book.sheets.filter(s=>!mapped.has(s.name)).map(s=>s.name)
  return '填充 '+mapped.size+' 张表'+(kept.length?' · 保留原样 '+kept.join('、'):'')
})
// The editable clarification stays on screen after a failed trial. The
// newest proposal owns the evidence for that trial.
const currentReply=computed(()=>proposal.value||clarification.value)
const design=computed(()=>currentReply.value?.design)
const excel=computed(()=>excelSkillReport(design.value?.skills))
const needsReview=computed(()=>needsTrialReview(check.value?.trial?.report,proposal.value?.referenceReview,proposal.value?.ruleReview)||!!proposal.value?.reviewNotes?.length||!!excel.value&&excel.value.status!=='done')
const omittedCells=computed(()=>(design.value?.unfilled||[]).map(({at,reason})=>{
  const [page,cell]=at.split('!')
  const name=props.book?.sheets?.[Number(page.slice(1))-1]?.name
  return {at:(name||page)+' · '+cell,reason}
}))
const stageCounts=computed(()=>new Map((design.value?.stages||[]).map(stage=>[stage.name,stage])))
const interpretation=computed(()=>(currentReply.value?.understood||[]).filter(x=>!understood.value.includes(x)))
const pending=computed(()=>hasEdits(proposal.value))
const outdated=computed(()=>base.value!==previewKey.value)
const patch=computed(()=>({...proposal.value,bindings:eligible.value,replaceOutputs:replace.value}))
const review=computed(()=>reviewChanges(props.plan,patch.value))
const visibleMarks=computed(()=>[...review.value.changed.bindings,...marks.value.filter(b=>problem(b))])
const canApply=computed(()=>hasEdits(patch.value))
const visiblePlan=computed(()=>verified.value?.plan||props.plan)
const sourceNames=computed(()=>visiblePlan.value.sources.map(s=>s.name))
const sheetNames=computed(()=>props.book?.sheets?.map(s=>s.name)||[])
const ruleItems=computed(()=>effectiveRules(visiblePlan.value))
const locks=computed(()=>{
  const selected=verified.value?.locks??settings.value.locks
  return Array.isArray(selected)?selected.filter(k=>k&&ruleItems.value.some(r=>sameTarget(r,k))):[]
})
const pinned=computed(()=>Array.isArray(settings.value.pinned)?settings.value.pinned.filter(n=>understood.value.includes(n)):[])
// Always pair a trial with the proposal it actually checked, even if the
// next turn asked a new question or failed before it produced a workbook.
const reviewTrial=computed(()=>verified.value?verified.value.check.trial:props.context.current)
const latestReview=computed(()=>verified.value?.proposal||props.context.appliedReview||
  (!reviewTrial.value&&!outdated.value&&!check.value?.error?currentReply.value:null))
const trialFailed=computed(()=>!outdated.value&&!!check.value?.error)
const report=computed(()=>reviewTrial.value?.report||(!verified.value&&props.context.trialError?{status:'ERROR'}:null))
const flagTrial=computed(()=>trialFailed.value||needsTrialReview(report.value,latestReview.value?.referenceReview,latestReview.value?.ruleReview))
const changes=computed(()=>verified.value&&!check.value?.error&&!outdated.value&&!checking.value?
  impact(verified.value.before,verified.value.plan,verified.value.previousTrial,verified.value.check.trial):null)
const changedTitle=computed(()=>verified.value&&changes.value?.naming?'本轮只改文件名':'本轮修改影响')
// Publish only verified pending changes to the navigation. The tree and
// its counts continue to represent the working draft until Apply.
watch([changes,needsReview,busy],([value,caution,running])=>{
  const steps=value&&!running?changeSet(props.plan,verified.value.plan):null
  props.context.showReview(steps?{changes:steps.map(c=>({...c,...ruleItems.value.find(r=>sameTarget(c,r)),
    pending:true,stage:stageCounts.value.get(c.name)})),caution}:null)
},{immediate:true})
onBeforeUnmount(()=>props.context.showReview(null))
function clearInspection(){props.context.clearInspection?.()}
function updateSettings(patch){
  props.plan.assistantRules=clone({...settings.value,...patch})
}
function toggleLock(rule){
  const index=locks.value.findIndex(l=>sameTarget(l,rule))
  const updated=[...locks.value]
  if(index<0)updated.push(targetOf(rule))
  else updated.splice(index,1)
  if(verified.value){
    verified.value.locks=updated
    // New or modified rules have no equivalent in the draft until Apply.
    if(changeSet(props.plan,verified.value.plan).some(c=>sameTarget(c,rule)))return
  }
  const saved=Array.isArray(settings.value.locks)?settings.value.locks.filter(l=>l&&!sameTarget(l,rule)):[]
  if(index<0)saved.push(targetOf(rule))
  updateSettings({locks:saved})
}
function togglePin(note){
  const next=pinned.value.includes(note)?pinned.value.filter(n=>n!==note):[...pinned.value,note]
  updateSettings({pinned:next,notes:understood.value})
}
function editNote(i,text){
  if(i>=0&&pinned.value.includes(understood.value[i]))return
  const notes=[...understood.value]
  if(i<0)notes.push(text)
  else if(text)notes[i]=text
  else notes.splice(i,1)
  const auto=!!savedNotes.value.length&&props.plan.instructions===savedNotes.value.join('；').slice(0,2000)
  understood.value=combineRules([],notes)
  if(verified.value)verified.value.confirmed=clone(understood.value)
  updateSettings({notes:understood.value})
  if(auto)props.plan.instructions=understood.value.join('；').slice(0,2000)
}
function locate(target){
  const rule=ruleItems.value.find(r=>sameTarget(r,target))||target
  const pending=!!verified.value&&changeSet(props.plan,verified.value.plan).some(c=>sameTarget(c,rule))
  props.context.locate({...rule,pending,stage:stageCounts.value.get(rule.name)})
}
function requestEdit(rule,remove){
  const label=titleFor(rule)
  prepareRequest(remove?'请移除'+label+'，调整必要的引用，保留其他配置。':'只修改'+label+'，',remove?null:targetOf(rule))
}
async function prepareRequest(prompt,only=null){
  onlyEdit.value=only
  failedAttempt.value=null;editingSupplement.value=false
  const draft=question.value.trim()
  question.value=prompt+draft
  tab.value='chat'
  await nextTick()
  composer.value?.focus()
}
function startRun(){
  const run={controller:new AbortController(),lastError:check.value?.error,lastDesign:proposal.value?.design}
  activeRun=run
  return run
}
const current=run=>!closed&&run===activeRun
function finish(run){
  if(!current(run))return
  activeRun=null
  if(run.attempt&&(run.attempt.modelReply||failure.value||check.value?.error))failedAttempt.value=run.attempt
  if(check.value&&!check.value.error)failedAttempt.value=null
  checking.value=busy.value=false
  showLatest()
}
function keepTrialError(run){
  if(!run.lastError)return
  proposal.value=run.splitFailure||{design:run.lastDesign}
  replace.value=false
  check.value={error:run.lastError}
}
function stopRun(timedOut=false){
  const run=activeRun
  if(!run)return
  if(!loaded.value)loading=null
  if(background.value&&!timedOut){
    const task=background.value
    api.pauseAssistant(props.context.code,task.id).then(async()=>{
      const status=await api.assistantStatus(props.context.code,task.id)
      if(background.value===task&&status.status==='paused')keepProgress(task,status)
    }).catch(e=>{failure.value=e.message})
  }
  run.controller.abort()
  if(!run.reviewOnly){
    if(busy.value)proposal.value=null
    keepTrialError(run)
  }
  failure.value=timedOut?'超过任务等待时限，已停止等待。草稿未修改。':'已停止本次请求，草稿未修改。'
  finish(run)
}
async function verify(run){
  if(outdated.value||closed)return
  const standalone=!run
  run??=startRun()
  check.value=null
  checking.value=true
  try{
    if(eligible.value.length!==marks.value.length){
      check.value={error:'有 '+(marks.value.length-eligible.value.length)+' 个标注无法写入，请核对上方标明的位置'}
      return
    }
    if(!canApply.value)return
    const conflict=protectedConflict(run.before||props.plan,applyProposal(props.plan,patch.value),locks.value,run.onlyEdit)
    if(conflict){check.value={error:conflict,protected:true};return}
    const result=await props.context.preview(patch.value)
    if(current(run)){
      check.value=result
      if(standalone&&!outdated.value&&!result.error)rememberVerified(run)
    }
  }catch(e){
    if(!current(run))return
    if(e.status===401)emit('unauthorized',e.message)
    check.value={error:e.message,transport:true}
  }finally{
    if(current(run))checking.value=false
    if(standalone)finish(run)
  }
}
const suggestion=computed(()=>props.book?'根据模板表头和当前数据源，帮我配置加工步骤并标注可填写的位置。':'结合当前数据源和已有规则，分析可生成的报表，先确认会影响结果的选择。')
let timer,lastProgress
watch([phase,checking],([label,trial])=>{
  const title=trial?'用本次文件复算结果':label
  if(title&&title!==phases.value.at(-1)?.title)phases.value.push({title,elapsed:elapsed.value})
},{flush:'sync'})
watch([phase,checking,()=>JSON.stringify(trace.value)],()=>{
  lastProgress=Date.now()
  waiting.value=false
})
watch(waiting,value=>{if(value)showLatest()})
watch(()=>busy.value||checking.value,active=>{
  clearInterval(timer)
  waiting.value=false
  if(active){
    elapsed.value=0
    const start=Date.now()
    lastProgress=start
    timer=setInterval(()=>{
      const now=Date.now()
      elapsed.value=Math.floor((now-start)/1000)
      waiting.value=now-lastProgress>=30000
      const selected=activeRun?.reviewOnly?modelId.value:route.value?.modelId
      const seconds=models.value.find(m=>m.id===selected)?.limits?.timeoutSeconds??1800
      if(now-lastProgress>=(seconds+30)*1000)stopRun(true)
    },1000)
  }
})
onBeforeUnmount(()=>{closed=true;clearInterval(timer);activeRun?.controller.abort()})
function showQuestions(card){
  reviewNotice.value=''
  clarification.value=card
  answers.value=Object.fromEntries(card.questions.map(q=>[q.id,{selected:[],custom:''}]))
}
// An opt-in alternative belongs to one request. Never apply an earlier
// answer set to edited choices or a new set of files.
const answerKey=()=>JSON.stringify([answers.value,understood.value,locks.value,pinned.value,onlyEdit.value])
const splitReady=computed(()=>!!splitIssue.value&&!!proposal.value.splitSuggestion&&
  proposal.value.splitAttempt?.key===answerKey()&&!question.value.trim()&&!editingSupplement.value&&!outdated.value)
function confirmAnswers(confirmed,change){
  understood.value=change?confirmed.map(rule=>rule===change.question+' '+change.previous
    ?change.question+' '+change.answer:rule):confirmed
  clarification.value=null
  answers.value={}
}
async function useSplitSuggestion(){
  if(!splitReady.value||busy.value||checking.value||props.locked)return
  const failed=proposal.value,attempt=failed.splitAttempt
  const run=startRun()
  run.before=calculationPlan(props.plan)
  run.splitFailure=failed
  run.onlyEdit=onlyEdit.value
  failure.value=''
  try{
    proposal.value={...failed.splitSuggestion,localFix:true}
    columns.value=projectedFields(props.plan,props.fields,proposal.value)
    replace.value=props.context.imported&&!!proposal.value.outputs?.length
    oneClick.value=attempt.fullLayout
    await verify(run)
    if(!current(run)||outdated.value)return
    if(!check.value||check.value.error||attempt.key!==answerKey()){
      failure.value=trialMessage(check.value?.error)||'回答或规则已改变，请重新提交。'
      keepTrialError(run)
      return
    }
    displayMessages([...attempt.conversation,
      {role:'user',id:crypto.randomUUID(),content:failed.splitAction},
      {role:'assistant',id:crypto.randomUUID(),content:'已按你选择的方式重新试算，请核对后应用。'}],true)
    confirmAnswers(combineRules(attempt.confirmed,[failed.splitAction]),failed.design?.updatedGroup)
    trace.value=[];route.value=null;usage.value=null;phases.value=[];healHistory.value=[]
    rememberVerified(run)
    onlyEdit.value=null
  }catch(e){
    if(current(run)){failure.value=assistantError(e);keepTrialError(run)}
  }finally{finish(run)}
}
async function reviewMissing(){
  if(!canReviewQuestions.value||busy.value||checking.value||props.locked||unavailable.value)return
  const card=clarification.value,key=previewKey.value
  const pending=pendingReview(card.questions,answers.value)
  const run=startRun()
  usage.value=null
  run.reviewOnly=true
  busy.value=true
  failure.value=reviewNotice.value=''
  phase.value='正在核对未推荐的选项'
  try{
    if(!await loadModels()||!current(run)||unavailable.value)return
    const a=agent.clone()
    const token=await api.csrf()
    if(!current(run))return
    a.headers={[token.headerName]:token.token}
    const workspaceId=await props.context.ensureWorkspace(run.controller.signal)
    if(!current(run))return
    if(!workspaceId||key!==previewKey.value){failure.value='文件已变更，请重新提问。';return}
    const layout=layoutHints(props.book).map(h=>card.directives?.[h.sheet]?{...h,directives:card.directives[h.sheet]}:h)
    a.setMessages(clone(a.messages.filter(m=>m.role==='user')))
    a.setState(clone({workspaceId,designVersion:1,imported:true,fullLayout:card.fullLayout,modelId:modelId.value,
      layout,plan:calculationPlan(props.plan),reviewQuestions:pending,confirmed:understood.value,lockedNotes:pinned.value}))
    await a.runAgent({abortController:run.controller},{onStateChanged:({state})=>{
      if(current(run)&&state?.usage?.budget)usage.value=state.usage
      if(current(run)&&state?.progress?.phase)phase.value=state.progress.phase
    }})
    if(!current(run)||card!==clarification.value||key!==previewKey.value)return
    const response=a.state?.proposal
    if(response?.mode!=='clarify'){failure.value=response?.message||'这次没能核对选项，原回答已保留。';return}
    const added=applyReview(card.questions,answers.value,response.questions,response.generatedBy)
    reviewNotice.value=added?'已补齐 '+added+' 项推荐，原回答已保留。':'暂时无法区分剩余选项，原回答已保留。'
  }catch(e){
    if(!current(run))return
    if(e.status===401)emit('unauthorized',e.message)
    if(e.status===403)props.context.forgetWorkspace?.()
    failure.value=assistantError(e)
  }finally{finish(run)}
}
async function ask(automatic=false,{manualRetry,resume,continuation}={}){
  if(background.value&&!resume){if(busy.value)await appendNote();return}
  if(busy.value||checking.value)return
  if(!resume&&!continuation&&unchangedReply.value){showLatest();return}
  const card=clarification.value
  if(automatic===true&&card){showLatest();return}
  if(card&&unanswered.value.length){
    failure.value='请先回答上方问题，补充说明会一并提交。'
    return
  }
  const previous=verified.value
  const imported=!previous&&props.context.imported
  let forcePropose=!!card
  const fresh=imported&&!props.plan.steps?.length&&!props.plan.bindings?.length&&!props.plan.split
  const extra=card?answerSupplement(card,question.value,editingSupplement.value):null
  const typed=automatic===true?'':card?extra.supplement:
    (manualRetry??answerSupplement({supplement:failedAttempt.value?.typed},question.value,editingSupplement.value).supplement)
  const content=automatic===true?(fresh?automaticGoal:layoutPrompt(props.book)):
    [reply.value,typed].filter(Boolean).join('\n')||(card?'请按当前已确认口径直接生成完整方案。':'')
  if(!content)return
  if(content.length>2500){failure.value='回答超过 2500 字，请精简补充说明。';return}
  const confirmed=card?combineRules(understood.value,[...answerRules(card.questions,answers.value),...pinned.value]):[...understood.value]
  if(card){
    if(typed!==card.supplement)delete card.groupChoice
    card.supplement=typed
    card.latestSupplement=extra.latestSupplement
    card.submittedReply=content
  }
  const run=startRun()
  const submittedKey=answerKey()
  run.attempt={automatic:automatic===true,typed}
  run.onlyEdit=onlyEdit.value
  run.before=calculationPlan(previous?.plan||props.plan)
  run.previousTrial=previous?.check.trial||props.context.current
  if(!card&&!continuation&&!resume){usage.value=null;phases.value=[]}
  else phases.value=[...phases.value.slice(-59),{title:resume?'重新连接后台任务':'接续上轮任务',elapsed:0}]
  route.value=reviewRoute({mode:mode.value,primary:modelId.value,advanced:advanced.value,plan:run.before,text:content,
    reference:!!props.context.referenceFile,retry:!!failedAttempt.value})
  tab.value='chat'
  clearInspection()
  // Dispatch owns this snapshot. Never clear the composer in a response
  // callback: the next draft may already contain the same words.
  if(!automatic)question.value=''
  editingSupplement.value=false
  failedAttempt.value=null
  trace.value=[]
  busy.value=true;failure.value='';proposal.value=null;check.value=null;phase.value='';healHistory.value=[];replace.value=false
  base.value=previewKey.value
  let workspaceId
  try{
    // Display immediately, including time spent loading models or uploading.
    const a=agent.clone()
    const history=requestHistory(a.messages,card)
    a.setMessages(history)
    const id=resume?.turn||crypto.randomUUID()
    if(automatic===true)automaticIds.add(id)
    if(card?.questions.length){
      card.submittedId=id
      decisionTurns.value=[...retainedDecisions(decisionTurns.value,history),captureDecision(id,card,answers.value,typed)]
    }
    a.addMessage({role:'user',id,content})
    displayMessages(a.messages)
    showLatest()
    const ready=await loadModels()
    if(!current(run))return
    if(!ready||unavailable.value){
      if(unavailable.value)failure.value=unavailableHint
      keepTrialError(run)
      return
    }
    if(route.value.deep&&advanced.value&&!models.value.some(m=>m.id===advanced.value)){
      failure.value='复杂任务所选模型已不可用，请在核对设置中重新选择。'
      return
    }
    route.value.modelId=route.value.deep&&advanced.value?advanced.value:modelId.value
    const token=await api.csrf()
    if(!current(run))return
    if(outdated.value){failure.value='草稿已改变，请重新提问。';return}
    a.headers={[token.headerName]:token.token}
    const draft=clone(calculationPlan(props.plan)),draftFields=clone(props.fields)
    const plan=previous?{...calculationPlan(previous.plan),instructions:draft.instructions}:draft
    const fields=previous?.check.availableColumns||previous?.columns||draftFields
    const fullLayout=!!card?.fullLayout||!!props.book&&(automatic===true||
      imported&&!history.length&&genericDesignGoal(content))
    const instructions=automatic===true?'':instructionText(card,answers.value,typed)
    const hints=layoutHints(props.book)
    const byLabel=fresh?namedCells(hints,instructions,card?.directives):card?.directives
    const directives=explicitCells(props.book,instructions,byLabel)
    const onlyOutputs=imported?explicitOutputs(instructions,card?.onlyOutputs):undefined
    const layout=hints.map(h=>Object.hasOwn(directives,h.sheet)?{...h,directives:directives[h.sheet]}:h)
    const conversation=clone(a.messages)
    phase.value=resume?'正在读取后台进度':card||continuation?'正在接续上轮任务':'同步临时工作区'
    workspaceId=resume?undefined:await props.context.ensureWorkspace?.(run.controller.signal,previous?plan:undefined)
    if(!current(run))return
    phase.value=card||continuation?'正在处理本次回答':''
    const newDesign=(workspaceId||resume)&&fresh
    const decisions=newDesign&&card?decisionTurn(card.questions,answers.value,typed):undefined
    if(decisions&&card.latestSupplement)decisions.latestSupplement=card.latestSupplement
    if(decisions&&card.groupChoice)decisions.groupChoice=card.groupChoice
    // A turn is committed only after a clarification or a verified proposal.
    // A failure leaves the original question card, answers and supplement editable.
    function commit(){
      displayMessages(a.messages,true)
      if(card)confirmAnswers(confirmed,proposal.value?.design?.updatedGroup)
      else if(confirmed.length)understood.value=combineRules(understood.value,confirmed)
    }
    let repair
    while(current(run)&&!outdated.value){
      a.setMessages(clone(conversation))
      // AG-UI uses structuredClone, which rejects nested Vue proxies from the card.
      a.setState(clone({taskId:id,workspaceId:repair?undefined:workspaceId,fullLayout,imported,
        pythonAnalysis:pythonAnalysis.value&&!repair&&supportsAnalysis(route.value.modelId),
        allowCheckpoints:true,checkpoint:continuation?.checkpoint||card?.checkpoint,
        resumedNotes:continuation?.notes,previousTask:continuation?.id||card?.taskId,extendBudget:continuation?.reason==='token_budget',
        designVersion:newDesign&&!repair?1:undefined,
        reviewMissing:(newDesign&&!repair&&!forcePropose)||undefined,decisions,
        plan,fields,fieldEnums:props.context.fieldEnums,modelId:route.value.modelId,layout,onlyOutputs,
        locks:locks.value,lockedNotes:pinned.value,onlyEdit:run.onlyEdit||undefined,
        deepReview:route.value.deep,modelReview:route.value.modelReview,
        confirmed,forcePropose:forcePropose||!!repair,repair}))
      let completedTask
      const update=({state})=>{
        if(!current(run))return
        if(state?.usage?.budget)usage.value=state.usage
        if(state?.progress?.steps||state?.trace){
          trace.value=state.trace||state.progress.steps
          showLatest()
        }
        if(state?.progress?.phase)phase.value=state.progress.phase
      }
      if(!repair&&!previous&&(workspaceId||resume)&&props.context.code){
        if(!resume){
          const code=props.context.code
          const started=await api.startAssistant(code,{state:a.state,messages:conversation,runId:id,threadId:id})
          if(!current(run)){
            if(!closed)await api.pauseAssistant(code,started.id)
            return
          }
          paused.value=null
          background.value={id:started.id,turn:id,typed,automatic:automatic===true,notes:continuation?.notes||[],started:Date.now()}
          noteStatus.value=''
        }
        const task=background.value
        while(current(run)){
          const result=await api.assistantStatus(props.context.code,task.id)
          if(!current(run))return
          if(outdated.value){
            background.value=null
            failure.value='草稿已改变，原任务结果不会应用到新文件。'
            return
          }
          update(result)
          if(result.status!=='running'){
            completedTask=task.id
            background.value=null
            if(!result.state?.proposal||result.state.proposal.pauseReason){
              keepProgress(task,result)
              if(result.state?.proposal?.message){failure.value=result.state.proposal.message;return}
              failure.value='任务已暂停，已保留上次要求。可从最近的确认步骤重试。'
              return
            }
            a.setState(result.state)
            for(const text of task.notes.slice(0,result.state.usage?.notesApplied||0)){
              confirmed.push(text)
              a.addMessage({role:'user',content:text,id:crypto.randomUUID()})
            }
            const pending=task.notes.slice(result.state.usage?.notesApplied||0)
            if(pending.length)question.value=[...pending,question.value].filter(Boolean).join('\n')
            a.addMessage({role:'assistant',content:result.state.proposal.message||'已完成本轮核对',id:crypto.randomUUID()})
            noteStatus.value=''
            resume=null
            break
          }
          await new Promise(resolve=>setTimeout(resolve,1200))
        }
      }else await a.runAgent({abortController:run.controller},{onStateChanged:update})
      if(!current(run))return
      if(outdated.value){failure.value='草稿已改变，请重新提问。';return}
      const res=a.state?.proposal
      if(!res)throw Error('未收到建议')
      if(res.failureKind==='modelReply'){
        // No candidate exists. Keep the user's turn for editing/retry, without
        // committing the failure or reviving a previous trial's error card.
        run.attempt.modelReply=true
        displayMessages(conversation)
        trace.value=[]
        return
      }
      const hasPatch=hasEdits(res)
      if(res.mode==='clarify'||!hasPatch){
        const canClarify=res.mode==='clarify'&&res.questions?.length
        const freshQuestions=remainingQuestions(res.questions||[],confirmed)
        const repeated=canClarify&&!freshQuestions.length&&forcePropose
        const questions=forcePropose&&canClarify?res.questions:freshQuestions
        if(res.trialError){
          check.value={error:trialMessage(res.trialError)}
          replace.value=false
          proposal.value={design:res.design,generatedBy:res.generatedBy,errorCode:res.errorCode,referenceReview:res.referenceReview,
            splitIssue:res.splitIssue,splitAction:res.splitAction,splitFileCount:res.splitFileCount,splitSuggestion:fresh?res.splitSuggestion:null,
            splitAttempt:res.splitSuggestion&&fresh?{key:submittedKey,conversation,confirmed,fullLayout}:null}
        }else if(!repair&&canClarify&&(!forcePropose||questions.length)){
          if(!forcePropose&&!questions.length){
            forcePropose=true
            continue
          }
          commit()
          showQuestions({message:res.message,taskId:completedTask,repeated,questions,checkpoint:res.checkpoint,generatedBy:res.generatedBy,understood:res.understood,design:res.design,referenceReview:res.referenceReview,fullLayout,directives,onlyOutputs})
          return
        }else{
          keepTrialError(run)
          if(res.design)proposal.value={design:res.design}
          // The server can report a model error in a normal SSE response.
          // Show it once, below the editable card, outside the next turn's history.
          failure.value=forcePropose&&res.questions?.length?'已保留你的回答。助手没有给出可试算的方案，草稿未修改。':
            res.message||'助手没有给出可试算的方案，草稿未修改。'
          displayMessages(conversation)
          return
        }
        displayMessages(a.messages)
        return
      }
      try{
        const compiled=res.design?.version===1||res.fallback===true
        const response=res.namingOnly&&plan.split?
          {...res,split:{...plan.split,pattern:res.split.pattern}}:compiled?res:normalizeProposal(res,plan,fields)
        columns.value=projectedFields(plan,fields,response)
        oneClick.value=fullLayout
        const change=compiled?response:resolveBindingSources(plan,columns.value,response,automatic===true&&!fresh?layout:[])
        proposal.value=previous?cumulativeProposal(draft,plan,change):change
        if(previous&&!hasEdits(proposal.value)){
          verified.value=null
          proposal.value=null
          a.addMessage({id:crypto.randomUUID(),role:'assistant',content:'修改后的配置与当前草稿一致，无需再次应用。'})
          commit()
          return
        }
        replace.value=previous?!!proposal.value.replaceOutputs:imported&&!!change.outputs?.length
        await verify(run)
      }catch(e){
        if(!current(run))return
        proposal.value={design:res.design}
        replace.value=false
        check.value={error:e.message}
      }
      if(!current(run)||outdated.value)return
      if(check.value?.error){
        run.lastError=check.value.error
        run.lastDesign=proposal.value?.design
      }
      // A compiled design has already been checked on the server. Never send
      // the complete plan back through the old unstructured repair path.
      const next=res.design?.version===1||res.fallback||check.value?.protected?null:nextRepair(healHistory.value,check.value?.error,false,check.value?.transport)
      if(!next){
        if(check.value&&!check.value.error){commit();rememberVerified(run);onlyEdit.value=null}
        else displayMessages(a.messages)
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
    if(!current(run))return
    if(e.status===401)emit('unauthorized',e.message)
    if(e.status===403&&resume){
      background.value=null
      question.value=resume.typed||question.value
    }
    if(e.status===403&&workspaceId)props.context.forgetWorkspace?.(workspaceId)
    keepTrialError(run)
    failure.value=assistantError(e)
  }finally{finish(run)}
}
function accept(){
  if(!check.value||check.value.error||outdated.value||checking.value)return
  const conflict=protectedConflict(verified.value?.plan||props.plan,applyProposal(props.plan,patch.value),locks.value)
  if(conflict){failure.value=conflict;return}
  const assistantRules={notes:understood.value,locks:locks.value,pinned:pinned.value}
  const metadata=Object.values(assistantRules).some(v=>v.length)||props.plan.assistantRules?{assistantRules}:{}
  verified.value=null
  emit('apply',{...patch.value,...metadata,instructions:understood.value.join('；').slice(0,2000)})
  proposal.value=null
}
// Persist only the proposal and conversation. Trial rows, previews and temporary
// server handles are rebuilt from the draft files.
watch([()=>busy.value||checking.value,background,paused,committed,understood,clarification,answers,decisionTurns,question,modelId,mode,advanced,proposal,replace],
  ([running],[wasRunning])=>{
    if(closed)return
    const finished=wasRunning&&!running
    const candidate=!outdated.value&&(verified.value?.proposal||proposal.value)
    props.context.chatChanged({
      paused:paused.value?clone(paused.value):null,background:background.value?clone(background.value):null,modelId:modelId.value,mode:mode.value,advanced:advanced.value,
      question:question.value||(busy.value?activeRun?.attempt?.typed:failedAttempt.value?.typed)||'',
      proposal:candidate&&hasEdits(candidate)?clone(candidate):null,
      replace:replace.value,oneClick:oneClick.value
    },finished||!!background.value)
  },{deep:true,flush:'post'})
watch(()=>props.requestId,id=>{
  if(!id||busy.value||checking.value)return
  if(clarification.value){showLatest();return}
  tab.value='chat'
  if(props.context.seed)question.value=props.context.seed
  if(!props.book&&!question.value.trim())return
  const automatic=!question.value.trim()
  ask(automatic)
},{immediate:true})
</script>
<template>
<aside class="assistant" :class="{'show-panel':tab!=='chat'}">
  <div class="row"><h2><FlowIcon name="sparkle"/>模板助手</h2><button class="link clear" :disabled="busy||checking" @click="clearChat">清空对话</button><button class="link" @click="emit('close')">收起</button></div>
  <small v-if="preparing" role="status">正在核对导入的数据…</small>
  <nav aria-label="助手功能" class="tabs">
    <button v-for="[id,name] in [['chat','对话'],['rules','处理规则'],['audit','试算核对']]" :key="id" type="button" :aria-pressed="tab===id" @click="tab=id">
      {{name}}<i v-if="id==='audit'&&flagTrial" title="有需要查看的试算结果" aria-label="待核对"></i>
    </button>
  </nav>
  <AssistantRules v-if="tab==='rules'" :draft="plan" :plan="visiblePlan" :notes="understood" :locks="locks" :locked-notes="pinned"
    :sheets="sheetNames" :suggested="!!verified" @adjust="prepareRequest('请按以下已确认的要求调整模板，其他设置保持不变。\n'+$event+'\n')"
    :disabled="busy||checking||locked" :ideas="!outdated?(design?.rules||interpretation):[]" @locate="locate" @request="requestEdit" @lock="toggleLock" @note="editNote" @pin="togglePin"/>
  <div v-if="tab==='audit'" class="audit-scroll">
    <p class="trial-source">{{verified?'助手建议 · 尚未应用':'当前模板'}} <span>自动核对，无需审批</span></p>
    <p class="trial-alert" v-if="trialFailed">本次调整未通过试算。{{report?'下方保留上一次的结果。':''}} <button class="link" @click="tab='chat'">查看原因</button></p>
    <TrialReport :report="report" :reference="latestReview?.referenceReview" :review="latestReview?.ruleReview" :sources="sourceNames" :sheets="sheetNames" :plan="visiblePlan"/>
    <div class="trial-actions">
      <button v-if="verified?.check.workbook" :disabled="busy||checking" @click="candidate.showModal()">查看建议预览</button>
      <button v-else-if="!verified&&context.hasPreview" :disabled="locked" @click="context.finalPreview()">查看文件预览</button>
      <button v-else-if="!verified&&context.canTrial&&!report?.fileCount" :disabled="busy||checking||locked" @click="context.trial()">试算当前模板</button>
      <button class="link" @click="tab='rules'">查看处理规则</button>
      <button v-if="verified" class="link" @click="tab='chat'">返回对话</button>
    </div>
    <details v-if="changes" class="impact-details">
      <summary>{{changedTitle}}</summary>
      <ProposalImpact :value="changes"/>
    </details>
  </div>
  <div class="row model" v-show="tab==='chat'">
    <select v-if="models.length>1||unavailable" aria-label="当前模型" v-model="modelId" :disabled="busy" @change="failure=''">
      <option v-if="unavailable" :value="modelId" disabled>请选择模型</option>
      <option v-for="m in models" :key="m.id" :value="m.id">{{m.name}}</option>
      <option v-if="!models.length" :value="null">本机 Ollama</option>
    </select>
    <span class="local" v-else>{{models[0]?.name||'本机 Ollama'}}</span>
    <select v-model="mode" aria-label="核对方式" :disabled="busy||checking">
      <option value="auto">自动核对</option><option value="standard">常规核对</option><option value="deep">深入复核</option>
    </select>
    <a v-if="isAdmin" href="#settings">模型设置</a>
  </div>
  <div class="row reference" v-show="tab==='chat'">
    <input hidden type="file" ref="referenceInput" accept=".xlsx,.zip" @change="selectReference($event.target.files[0]);$event.target.value=''">
    <button class="link" :disabled="busy||checking" @click="referenceInput.click()">参考成品{{context.referenceFile?' · 更换':' ＋'}}</button>
    <span v-if="context.referenceFile" :title="context.referenceFile.name">{{context.referenceFile.name}}</span>
    <button v-if="context.referenceFile" class="link" :disabled="busy||checking" aria-label="清除参考成品" @click="context.setReferenceFile(null)">×</button>
  </div>
  <div v-show="tab==='chat'" class="analysis-control">
    <label class="analysis-toggle">
      <span>Python 辅助核算</span>
      <input type="checkbox" role="switch" aria-describedby="analysis-hint"
        :checked="pythonAnalysis&&analysisAvailable" :disabled="!analysisAvailable||busy||checking"
        @change="pythonAnalysis=$event.target.checked"/>
    </label>
    <small id="analysis-hint">{{analysisHint}}</small>
  </div>
  <div v-show="tab==='chat'" class="data-access">
    <details>
      <summary>{{sampleAccess?'模型可读脱敏样本':'模型不读取源表行'}}</summary>
      模型可见配置、表头、短标签、统计、部分代码值及对话。<template v-if="!busy&&mode==='auto'&&advanced&&advanced!==modelId">复杂任务模型{{models.find(m=>m.id===advanced)?.allowSampleRows?'可读取脱敏样本':'不读取样本'}}。</template>
    </details>
    <MaskingRules :disabled="busy||checking" @unauthorized="emit('unauthorized',$event)"/>
  </div>
  <details v-show="tab==='chat'"><summary>长期规则与核对设置</summary>
    <label v-if="models.length>1||advanced">复杂任务模型
      <select aria-label="复杂任务模型" v-model="advanced" :disabled="busy||checking">
        <option :value="null">沿用当前模型</option>
        <option v-for="m in models" :key="m.id" :value="m.id">{{m.name}}</option>
      </select>
    </label>
    <p>自动核对会在跨表、比对成品或重试时增加本地检查。指定复杂任务模型后，这类任务会交给它设计并复核。深入复核会额外请求一次模型检查配置。</p><label>每次都要遵守的处理要求 · 随模板保存
    <textarea v-model="plan.instructions" :disabled="locked||busy||checking" rows="3" placeholder="描述角色、目标和业务约束，随模板保存" maxlength="2000"></textarea>
  </label></details>
  <div v-show="tab==='chat'" ref="thread" class="thread" aria-live="polite">
    <template v-for="m in transcript" :key="m.id">
      <DecisionHistory v-if="m.items" :items="m.items"/>
      <p v-else :class="{user:m.role==='user'}">{{m.content}}</p>
    </template>

    <details v-if="!busy&&design?.goal" class="interpretation design-summary">
      <summary>助手理解 · {{design.scope==='split'?'按组分文件':design.scope==='single'?'单个工作簿':'文件范围待确认'}}</summary>
      <p>{{design.goal}}</p>
      <p v-if="processLabels[design.process]">加工范围 · {{processLabels[design.process]}}</p>
      <ul v-if="design.rules?.length"><li v-for="(rule,i) in design.rules" :key="i">{{rule}}</li></ul>
      <p v-if="design.corrections?.length">局部修正过{{design.corrections.join('、')}}</p>
    </details>
    <details v-else-if="!busy&&interpretation.length" class="interpretation">
      <summary>助手理解 · 待核对</summary>
      <ul><li v-for="(rule,i) in interpretation" :key="i">{{rule}}</li></ul>
    </details>
    <button type="button" v-if="understood.length" class="link confirmed" @click="tab='rules'">已确认 {{understood.length}} 条要求 · 查看或调整 →</button>
    <details v-if="!busy&&!replyFailed&&excel" class="excel-check" :class="excel.status">
      <summary>Excel 核对 · {{excel.summary}}</summary>
      <section v-for="(item,index) in excel.items" :key="index">
        <header><strong>{{item.name}}</strong><span :class="item.status">{{item.label}}</span></header>
        <p v-if="item.summary">{{item.summary}}</p>
        <ul v-if="item.details.length">
          <li v-for="(detail,i) in item.details" :key="i">{{detail}}</li>
        </ul>
      </section>
    </details>
    <div v-if="clarification?.questions.length" class="clarify-card">
      <p v-if="clarification.repeated" class="waiting">上次回答后仍未通过核验。请核对下方选项，或补充具体取数规则。</p>
      <span v-if="clarification.checkpoint" class="checkpoint-progress">第 {{clarification.checkpoint.round+1}} 轮确认 · 已保留{{checkpointProgressText}}</span>
      <small v-if="clarification.generatedBy" class="model-origin">{{clarification.questions.some(q=>q.localEvidence)?'本地统计与 '+clarification.generatedBy+' 分析':'由 '+clarification.generatedBy+' 生成'}}</small>
      <div class="clarify-head">
        <b class="clarify-title">请确认关键口径 · {{clarification.questions.length}} 项</b>
        <button v-if="recommendations.length" type="button" class="rec-all" :disabled="busy||checking||!openRecommendations.length"
          @click="pickRecommended">{{openRecommendations.length?'一键采纳推荐':'已保留当前选择'}}</button>
      </div>
      <p v-if="clarification.message&&clarification.message!=='请确认会影响结果的取数规则。'" class="clarify-intro">{{clarification.message}}</p>
      <p class="clarify-status" role="status">{{unanswered.length?'还需确认 '+unanswered.length+' 项':'已全部回答'}} · 提交后直接试算</p>
      <p v-if="unanswered.length" class="rec-hint">
        <template v-if="openRecommendations.length">可采纳 {{openRecommendations.length}} 项，保留手动回答。</template>
        <template v-if="manualQuestions.length">第 {{manualQuestions.join('、')}} 题需你判断。</template>
        <button v-if="canReviewQuestions" type="button" class="link supplement-recs" :disabled="busy||checking||locked||unavailable" @click="reviewMissing">补齐推荐</button>
      </p>
      <small v-if="reviewNotice" class="reason" role="status">{{reviewNotice}}</small>
      <div class="clarify-question" v-for="(q,idx) in clarification.questions" :key="q.id" :data-unanswered="!answered(answers[q.id])" role="group" :aria-label="q.question">
        <div class="question-heading">
          <span class="question-index">{{idx+1}}</span><b>{{q.question}}</b>
          <small v-if="q.options?.length">{{q.multi?'多选':'单选'}}</small>
        </div>
        <small v-if="!canRecommend(q)&&!answered(answers[q.id])" class="manual-choice">{{q.reviewNote||'依据不足，请按实际业务选择或补充说明。'}}</small>
        <p v-if="q.localEvidence" class="muted">组数来自本地统计，已排除空值。若另一张表没有对应列，请一并说明明细如何分配。</p>
        <ul class="options" v-if="q.options?.length">
          <li v-for="(option,i) in q.options" :key="i">
            <button type="button" class="opt-chip" :class="{multi:q.multi,recommended:option===q.recommendedOption&&canRecommend(q)}" :disabled="busy||checking"
              :aria-pressed="answers[q.id].selected.includes(option)" @click="toggleOption(q,option)">
              <span class="opt-check" aria-hidden="true"></span>
              <span>{{option}}</span>
              <em v-if="option===q.recommendedOption&&canRecommend(q)" class="rec-tag" aria-hidden="true">{{q.recommendationSource==='comparison'?'推荐 · 待确认':q.recommendationSource==='reference'?'推荐 · 成品核对':'推荐'}}</em>
            </button>
          </li>
        </ul>
        <small v-if="q.reason" class="reason" :class="{evidence:canRecommend(q)}"><span v-if="q.recommendationSource==='comparison'">{{q.reviewedBy&&q.reviewedBy!==clarification.generatedBy?q.reviewedBy:'助手'}}判断 · </span>{{q.reason}}</small>
        <input v-model="answers[q.id].custom" maxlength="2500" :disabled="busy||checking" placeholder="或补充其他说明…" :aria-label="'补充说明 '+(idx+1)" @keydown.enter="onComposerKey">
      </div>
      <div class="review-actions">
        <button class="primary" :disabled="busy||locked||checking||unanswered.length>0||!!unchangedReply" @click="submitAnswers()">提交回答</button>
        <button v-if="unanswered.length&&unanswered.every(canRecommend)" :disabled="busy||locked||checking" @click="submitAnswers(true)">用推荐补齐并试算</button>
      </div>
    </div>
    <button v-else-if="clarification" :disabled="busy||checking" @click="submitAnswers(true)">按当前理解直接生成方案</button>
    <div v-if="route&&!busy&&!checking" class="route">{{route.deep?(route.modelReview?'深入复核':'加强本地核对'):'常规核对'}} · {{route.reason}} · {{models.find(m=>m.id===route.modelId)?.name}}</div>
    <div v-if="usage" class="route meter">
      Token {{usage.estimated?'约用':'已用'}} {{usage.used.toLocaleString()}} · 剩余 {{usage.remaining.toLocaleString()}}
      <span v-if="!busy&&!checking"> · 本轮 {{elapsed}} 秒</span>
    </div>
    <details v-if="phases.length&&!busy&&!checking" class="phase-history">
      <summary>处理记录 · {{phases.length}} 个阶段</summary>
      <div v-for="(p,i) in phases" :key="i"><time>{{p.elapsed}}s</time> {{p.title}}</div>
    </details>
    <details class="trace" v-if="!busy&&trace.length">
      <summary>{{traceSummary(trace,!!check&&!check.error)}}</summary>
      <div v-for="step in trace" :key="step.id" :class="{earlier:step.status==='error'}">{{traceLine(step)}}</div>
    </details>
    <div v-if="!busy&&proposal&&(pending||check?.error)" class="proposal">
      <small v-if="proposal.localFix" class="model-origin">已在本地重新试算</small>
      <small v-else-if="proposal.generatedBy" class="model-origin">由 {{proposal.generatedBy}} 生成</small>
      <h3>{{pending?'建议修改 · 尚未应用':splitIssue?'有些行无法分到文件':groupIssue?'请选择明细分配方式':'请核对试算问题'}}</h3>
      <div class="diff" v-if="review.changed.split">
        <b>按 {{proposal.split.input}} · {{proposal.split.field}} 分别生成 Excel</b>
        <button type="button" class="link jump" @click="locate({type:'pattern'})">定位</button>
        <p>文件名 {{proposal.split.pattern||'{序号}_{分组}'}}</p>
        <p v-for="(field,name) in proposal.split.keys" :key="name">{{name}} 对应 {{field}}</p>
      </div>
      <template v-for="(label,key) in sections" :key="key">
        <div class="diff" v-for="(s,i) in review.changed[key]" :key="i">
          <b>{{plan[key].some(x=>key==='outputs'?x.sheet===s.sheet:x.name===s.name)?'修改':'新增'}}{{label}} · {{s.name||s.sheet}}</b>
          <button type="button" class="link jump" @click="locate({type:key.slice(0,-1),name:s.name||s.sheet,title:s.name||s.sheet,text:description(s)})">定位</button>
          <p>{{description(s)}}</p>
          <small v-if="key==='steps'&&stageCounts.has(s.name)" class="step-count">本地试算 {{stageCounts.get(s.name).rows}} 行 · {{stageCounts.get(s.name).columns}} 列</small>
        </div>
      </template>
      <div class="diff" v-for="(b,i) in visibleMarks" :key="'binding'+i">
        <b>{{b.sheet}} · {{b.cell}}</b>
        <button type="button" class="link jump" @click="locate({type:'binding',name:b.sheet,cell:b.cell})">定位</button>
        <p>{{b.input}} · {{b.field}} → {{modes[b.mode]}}</p>
        <p class="bad" v-if="problem(b)">跳过 · {{problem(b)}}</p>
      </div>
      <p v-for="name in proposal.remove?.steps" :key="name">移除加工步骤 · {{name}}</p>
      <p v-for="b in proposal.remove?.bindings" :key="b.sheet+b.cell">移除标注 · {{b.sheet}} {{b.cell}}</p>
      <p v-if="proposal.remove?.split">取消分文件，保留单个工作簿</p>
      <p v-if="proposal.stepOrder">步骤顺序 · {{proposal.stepOrder.join(' → ')}}</p>
      <p v-for="s in review.removed" :key="s.sheet">移除原输出表 · {{s.sheet}}</p>
      <details v-if="review.kept.length"><summary>沿用原有配置 · {{review.kept.length}} 项</summary>{{review.kept.join('、')}}</details>
      <p v-if="pending&&mappingSummary">{{mappingSummary}}</p>
      <details v-if="pending&&omittedCells.length" class="omissions">
        <summary>保留原样的位置 · {{omittedCells.length}} 处</summary>
        <p v-for="item in omittedCells" :key="item.at">{{item.at}}　{{item.reason}}</p>
      </details>
      <p v-if="outdated">草稿已改变，请重新提问。</p>
      <label v-if="!clarification&&context.imported&&proposal.outputs?.length&&!proposal.remove&&!proposal.replaceOutputs" class="replace"><input type="checkbox" v-model="replace" :disabled="checking||outdated" @change="verify()">仅保留建议中的输出表</label>
      <ProposalImpact v-if="changes" :value="changes" :title="changedTitle"/>
      <div v-if="!outdated&&!checking" class="check" :class="{caution:needsReview}">
        <details class="heals" v-if="healHistory.length">
          <summary>{{healSummary(healHistory,!!check?.error)}}</summary>
          <p v-for="entry in healHistory" :key="entry.attempt">第 {{entry.attempt}} 次 · {{trialMessage(entry.error)}}</p>
        </details>
        <div v-if="splitIssue" class="split-recovery" role="status">
          <p>{{splitSource?splitIssue.message.replace('（'+splitIssue.table+'）','「'+splitSource+'」'):splitIssue.message}}</p>
          <template v-if="splitReady">
            <p class="split-action">{{proposal.splitAction}}<strong v-if="proposal.splitFileCount">预计生成 {{proposal.splitFileCount}} 份文件。</strong>源文件不变。</p>
            <button class="primary" type="button" :disabled="locked||busy||checking" @click="useSplitSuggestion">按此方案试算</button>
          </template>
          <small v-else-if="proposal.splitSuggestion">回答或要求有修改，请提交后重新试算。</small>
          <small>{{clarification?'已保留你的回答，':''}}草稿未修改。也可以在下方说明这些行该如何处理。</small>
          <button type="button" class="link" @click="composer?.focus()">补充处理方式</button>
        </div>
        <div v-else-if="groupIssue" class="group-recovery">
          <p role="status">{{check.error}}</p>
          <p>选择下方方案会替换原分组回答并重新试算，其他回答保留。</p>
          <button v-for="option in groupIssue.options" :key="option" type="button" :class="{recommended:option===groupIssue.recommendedOption}"
            :disabled="locked||busy||checking||outdated||!!unanswered.length" @click="useGroup(option)"><strong v-if="option===groupIssue.recommendedOption">采纳推荐并试算 · </strong>{{option}}</button>
          <small v-if="groupIssue.reason" class="evidence">{{groupIssue.reason}}</small>
          <small>也可以在下方补充具体的分配规则后发送。</small>
        </div>
        <template v-else-if="check?.error">
          <p class="bad">{{proposal.errorCode==='DESIGN_INVALID'?'需补充规则':'试跑未通过'}} · {{trialMessage(check.error).replace(/[。]+$/,'')}}。草稿未修改。</p>
        </template>
        <template v-else-if="check">
          <b>{{needsReview?'试跑完成 · 有待核对项':check.filled?'试跑通过 · 已验证版式填充':'试跑通过'}}</b>
          <button class="link audit-open" @click="tab='audit'">查看试算核对<span v-if="check.trial?.report?.detailRows!=null"> · {{check.trial.report.detailRows}} 行明细</span> →</button>
          <p v-for="issue in proposal.ruleReview?.issues" :key="issue" class="review-note">{{issue}}</p>
          <p v-for="note in proposal.reviewNotes" :key="note" class="review-note">{{note}}</p>
          <div v-if="check.files">共 {{check.files}} 份文件 · 已预览第一份</div>
          <template v-if="!check.files||!check.filled">
            <div v-for="o in check.outputs" :key="o.sheet">{{o.sheet}}　{{check.files?'':o.before==null?'新增':o.before+' →'}} {{o.rows}} 行</div>
          </template>
        </template>
      </div>
      <div class="review-actions">
        <button v-if="check?.workbook&&!outdated" @click="candidate.showModal()">预览建议结果</button>
        <button v-if="!groupIssue&&!splitIssue&&proposal.errorCode!=='FORMULA_MISSING_COLUMN'" class="primary" :disabled="busy||locked||checking||outdated||!canApply||!check||!!check.error" @click="accept">应用并试算</button>
        <button v-if="!(verified&&check?.error)" class="link" :disabled="checking" @click="dismiss">忽略</button>
      </div>
    </div>
    <button v-if="verified&&!busy&&!checking&&(!pending||check?.error)" class="link restore" type="button" @click="restoreVerified">恢复上次试算通过的方案</button>
    <div v-if="replyFailed" class="failure reply-failed" role="status">
      <strong>助手这次没能生成方案</strong>
      <p>文件和{{clarification?'回答':'要求'}}都已保留，无需重新上传。</p>
      <button v-if="retry&&!unavailable&&!unanswered.length" type="button" class="primary"
        :disabled="locked||busy||checking" @click="retryLast">重新生成</button>
    </div>
    <p v-else-if="failure" class="bad failure" role="alert">{{failure}}</p>
    <div v-if="busy||checking" class="live" role="status">
      <div><div v-if="route">{{models.find(m=>m.id===route.modelId)?.name}} · {{route.reason}}</div>
        <span>{{progress}}</span>
        <div class="trace" v-for="step in trace.slice(-2)" :key="step.id" :class="{earlier:step.status==='error'}">{{traceLine(step)}}</div>
        <div v-if="waiting" class="waiting">已超过 30 秒没有新进度。可以继续等待，或停止后重试。</div>
      </div><time>已用时 {{elapsed}}s</time>
    </div>
  </div>
  <button v-if="!messages.length&&tab==='chat'" class="prompt" @click="question=suggestion">{{suggestion}}</button>
  <dialog ref="candidate" class="candidate">
    <div class="row"><h2>建议结果 · 尚未应用</h2><button @click="candidate.close()">返回核对</button></div>
    <WorkbookPreview v-if="verified?.check.workbook||check?.workbook&&!outdated" :result="verified?.check.workbook||check.workbook"/>
  </dialog>
  <form v-show="tab==='chat'" @submit.prevent="!locked&&ask()">
    <small v-if="onlyEdit">限改{{titleFor(onlyEdit)}} <button type="button" class="link" @click="onlyEdit=null">取消限制</button></small>
    <button v-if="paused&&!busy&&!checking" type="button" @click="continueTask">{{paused.reason==='token_budget'?'追加一份模型预算并继续':paused.checkpoint?'从已保存的加工步骤继续':'继续上次要求'}}</button>
    <button v-if="background&&!busy&&!checking" type="button" @click="ask(background.automatic,{manualRetry:background.typed,resume:background})">查看后台任务进度和结果</button>
    <small v-if="background&&busy">{{noteStatus||'任务在后台执行，保存草稿后可重新打开查看。'}}</small>
    <small id="assistant-requirements" class="requirement-hint">{{requirementHint}}</small>
    <button v-if="retry&&failedAttempt.typed&&!busy&&!checking" class="link edit-last" type="button" @click="editLast">{{clarification?'重新编辑补充说明':'重新编辑上次要求'}}</button>
    <small v-if="editingSupplement">正在修改已提交的补充说明，发送后替换原文。</small>
    <small v-else-if="failedAttempt?.typed&&!clarification">继续补充会带上上次要求。<button type="button" class="link" @click="failedAttempt=null;failure=''">不带上次要求</button></small>
    <small v-else-if="verified&&!busy&&!checking">可继续修改上次试算通过的方案，应用后才会更新草稿。</small>
    <textarea ref="composer" aria-label="给模板助手的要求" aria-describedby="assistant-requirements" v-model="question" maxlength="2500" rows="3" :placeholder="clarification?.supplement?'输入新的补充说明…':verified?'还想改哪一步、哪个条件或单元格？':'输入处理要求或补充说明…'" @keydown.enter="onComposerKey"></textarea>
    <div class="composer-foot">
      <button v-if="retry&&!replyFailed&&!groupIssue&&!splitIssue&&!unavailable&&!busy&&!checking" type="button" class="retry" :disabled="locked||!!unanswered.length" @click="retryLast">{{retry==='answers'?'重试本次回答':'重试上次要求'}}</button>
      <small v-else>Enter 发送 · Shift+Enter 换行</small>
      <button v-if="background&&busy&&question.trim()" type="button" @click="appendNote">追加要求</button>
      <button v-if="busy||checking" type="button" @click="stopRun()">停止</button>
      <button v-else-if="!background" class="primary" :disabled="locked||!question.trim()">发送要求</button>
    </div>
  </form>
</aside>
</template>
<style scoped>
.tabs{display:grid;grid-template-columns:.8fr 1fr 1fr;border-bottom:var(--edge);gap:4px}
.tabs button{position:relative;box-shadow:none;background:transparent;color:var(--secondary);border:0;border-radius:0;height:33px;padding:0 2px;font-size:13px}
.tabs button[aria-pressed=true]{color:var(--green);font-weight:600;box-shadow:inset 0 -2px var(--green)}
.tabs i{display:inline-block;margin:0 0 6px 4px;width:6px;height:6px;border-radius:50%;background:#bc710b}
.audit-scroll{overflow:auto;overscroll-behavior:contain;min-height:0;padding:0 3px 10px}
.trial-source{display:flex;flex-wrap:wrap;align-items:baseline;justify-content:space-between;margin:4px 4px 10px;font-size:12px;color:var(--secondary)}
.trial-alert{font-size:13px;color:#915300;margin:0 4px 10px}
.trial-actions{display:flex;gap:5px 12px;flex-wrap:wrap;margin:0 4px}
.trial-actions button,.trial-alert button{height:28px;font-size:12px}
.trial-actions button.link,.trial-alert button.link{padding:0}
.audit-scroll .impact-details{margin:14px 4px 0}
.impact-details summary{cursor:pointer;color:var(--green)}
.meter{font-variant-numeric:tabular-nums}
.phase-history{line-height:1.8}
.phase-history time{display:inline-block;font-variant-numeric:tabular-nums;min-width:34px}
.route{font-size:12px;color:var(--secondary);margin:8px 0}
.model select[aria-label="核对方式"]{width:96px;flex:none;padding-inline:6px}
.model select[aria-label="当前模型"],.model .local{flex:1}
.assistant button.jump{padding:0 4px;margin-left:5px;font-size:12px;height:auto}
.assistant button.audit-open{display:block;font-size:12px;padding:0;height:26px}
.model select,.model span{min-width:0;max-width:75%;height:30px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.model a{white-space:nowrap;color:var(--green);font-size:12px}
.assistant{
  min-width:0;padding:16px;display:flex;flex-direction:column;gap:9px;
  border-left:var(--edge);border-radius:0 0 12px;background:#fbfdfc;overflow-wrap:anywhere
}
.row,.row h2,.review-actions,.assistant .replace{display:flex;align-items:center;gap:8px}
.row button{margin-left:auto}
.row .clear+button{margin-left:0}
.row .clear{font-size:12px;color:var(--secondary)}
.reference span{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:12px}
.reference button{flex:none}
.analysis-control{border-top:var(--edge);padding-top:7px}
.assistant .analysis-toggle,.data-access{display:flex;align-items:center;justify-content:space-between;gap:10px}
.analysis-toggle{min-height:28px;font-weight:550;cursor:pointer}
.analysis-toggle input[type=checkbox]{appearance:none;flex:none;width:34px;height:20px;border-radius:12px;margin:0;padding:3px;border:0;background:#939f99;cursor:pointer}
.analysis-toggle input::before{content:"";display:block;background:white;border-radius:50%;width:14px;height:14px;box-shadow:0 1px 2px #0002}
.analysis-toggle input:checked{background:var(--green)}
.analysis-toggle input:checked::before{transform:translateX(14px)}
.analysis-toggle input:disabled{cursor:not-allowed;opacity:.55}
.analysis-control small{display:block;margin-top:2px;line-height:1.55}
.data-access{align-items:baseline}
.data-access details{min-width:0}
.data-access summary{cursor:pointer}
@media(prefers-reduced-motion:no-preference){.analysis-toggle input::before{transition:transform .15s}}
.trace{font-size:12px;line-height:1.8;color:var(--green)}
.trace .earlier,.trace.earlier{color:#805000}
.live{display:flex;align-items:center;gap:8px;padding:10px;background:var(--soft);border-radius:8px;font-size:12px;color:#0f6b48}
.live::before{content:"";flex:none;width:7px;height:7px;border-radius:50%;background:currentColor;animation:pulse 1.6s ease-in-out infinite}
.live time{flex:none;margin-left:auto;font-variant-numeric:tabular-nums}
.live>div{min-width:0}
.waiting{color:#805000;line-height:1.6;margin-top:5px}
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
.design-summary p{margin:6px 0;line-height:1.6}
.thread .excel-check{margin:8px 0;background:white;border:var(--edge);border-radius:9px;padding:0 10px;line-height:1.6}
.excel-check summary{padding:9px 0;color:var(--ink);cursor:pointer}
.excel-check section{border-top:var(--edge);padding:8px 0}
.excel-check header{display:flex;gap:8px;align-items:baseline;justify-content:space-between;color:var(--ink)}
.excel-check header span{flex:none;font-weight:550}
.excel-check .done{color:var(--green)}
.excel-check .review,.excel-check.review summary{color:#805000}
.excel-check .error,.excel-check.error summary{color:#a3381c}
.excel-check p,.excel-check ul{margin:4px 0 0}
.excel-check ul{padding-left:17px}
.step-count{display:block;margin-top:4px;font-variant-numeric:tabular-nums;color:var(--secondary)}
.thread>p{margin:0 18px 10px 0;background:#f2f5f4;border-radius:12px 12px 12px 3px;padding:9px 12px;width:fit-content}
.thread>p.user{margin:0 0 10px auto;max-width:calc(100% - 18px);background:#0f6b48;color:white;border-radius:12px 12px 3px 12px}
.reply-failed{margin:10px 0 0;padding:12px;background:#f2f5f4;border-radius:12px 12px 12px 3px;line-height:1.6}
.reply-failed p{margin:3px 0 0;color:var(--secondary)}
.reply-failed button{margin-top:10px;min-height:34px;padding:0 14px}
.thread .confirmed{display:block;font-size:12px;color:var(--green);margin:0 0 8px;padding:0 1px;height:28px}
.checkpoint-progress{display:inline-block;margin:0 0 6px;padding:3px 9px;border-radius:12px;color:var(--green);background:color-mix(in srgb,var(--green) 9%,transparent);font-size:12px}
.clarify-card{min-width:0;margin:8px 0 12px}
.clarify-head{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
.clarify-intro{font-size:12px;color:var(--secondary);margin:4px 0 0}
.clarify-status{margin:6px 0 0;color:var(--secondary);font-size:12px}
.clarify-title{font-size:13px;color:var(--ink)}
.clarify-head .rec-all{min-height:30px;padding:4px 10px;font-size:12px;font-weight:600;color:white;background:var(--green);border-color:var(--green)}
.clarify-head .rec-all:disabled{color:var(--secondary);background:var(--soft);border-color:transparent;opacity:1}
.clarify-card button.supplement-recs{height:auto;font-size:12px;text-decoration:underline;padding:0 4px}
.clarify-card .rec-hint{margin:5px 0;color:var(--green);font-size:12px}
.model-origin,.reason{display:block;font-size:12px;overflow-wrap:anywhere;line-height:1.55;color:var(--secondary)}
.model-origin{margin-bottom:6px}
.reason{margin-top:5px}
.interpretation{margin:8px 0;overflow-wrap:anywhere}
.interpretation ul{padding-left:18px;margin:6px 0;font-size:13px;line-height:1.6}
.clarify-question{margin:10px 0;min-width:0;border:1px solid #d8e4dd;border-radius:11px;background:white;padding:12px;font-size:13px;line-height:1.55;overflow-wrap:anywhere}
.question-heading{display:flex;align-items:flex-start;gap:8px}
.question-heading b{flex:1;min-width:0;font-weight:600;white-space:pre-wrap}
.question-heading small{flex:none;line-height:21px;font-size:11px}
.question-index{flex:none;display:grid;place-items:center;border-radius:6px;background:var(--soft);color:var(--green);width:21px;height:21px;font-size:12px;font-weight:600}
.clarify-question small{color:var(--secondary)}
.clarify-question small.manual-choice{display:block;font-size:12px;margin-top:3px}
.options{display:grid;grid-template-columns:minmax(0,1fr);gap:6px;list-style:none;margin:10px 0 0;padding:0}
.options li{min-width:0}
.options button.opt-chip{display:flex;align-items:flex-start;justify-content:flex-start;gap:8px;width:100%;height:auto;min-height:38px;padding:8px 9px;border-radius:7px;font-size:13px;line-height:1.55;text-align:left;white-space:normal;overflow-wrap:anywhere;box-shadow:none}
.options .opt-chip span:nth-child(2){flex:1;min-width:0;white-space:pre-wrap}
.options .opt-chip .opt-check{width:15px;height:15px;flex:none;display:grid;place-items:center;border:1.25px solid #99ada3;background:white;border-radius:50%;margin:2px 0 0}
.options .opt-chip.multi .opt-check{border-radius:4px}
.options .opt-chip[aria-pressed=true] .opt-check{border-color:var(--green);background:var(--green)}
.options .opt-chip[aria-pressed=true] .opt-check:after{content:'';width:5px;height:5px;background:white;border-radius:50%}
.options .opt-chip.multi[aria-pressed=true] .opt-check:after{width:4px;height:8px;border:solid white;border-width:0 2px 2px 0;border-radius:0;transform:rotate(45deg);margin-top:-2px;background:none}
.options .opt-chip:focus-visible{outline:2px solid var(--green);outline-offset:1px}
@media(prefers-reduced-motion:no-preference){.options button.opt-chip{transition:background-color .14s,border-color .14s}}
.options .opt-chip .rec-tag{flex:none;padding:1px 5px;border-radius:5px;background:var(--green);color:white;font-style:normal;font-size:11px;font-weight:600;line-height:1.5;white-space:nowrap}
.options button.opt-chip.recommended[aria-pressed=false],.thread .group-recovery button.recommended{background:#f4fcf7;border-color:#90cbaa;color:#105b3b}
.clarify-question small.evidence,.group-recovery small.evidence{color:#176343}
.options .opt-chip[aria-pressed=true]{background:var(--soft);border-color:var(--green);color:var(--green);font-weight:550}
.options .opt-chip[aria-pressed=true] .rec-tag{background:var(--green);color:white}
.clarify-question input{display:block;margin-top:7px;width:100%;min-width:0;height:32px;border:1px solid var(--border-input);padding:0 9px;border-radius:6px;font-size:12px}
.clarify-card .review-actions{padding:2px 0 0}
.clarify-card .review-actions button{height:34px;flex:auto}
.proposal{background:white;border:1px solid var(--accent-border);border-radius:10px;padding:13px;box-shadow:0 4px 12px rgba(15,107,72,.06);font-size:12px}
.proposal h3{margin:0 0 10px;color:var(--green)}
.diff{border-top:var(--edge);padding:8px 0}
.diff p{color:var(--secondary);margin-top:3px}
.proposal>p,.proposal details{margin:6px 0}
.check{margin:12px 0;padding:8px 10px;border-radius:7px;background:#edf9f2;color:#125e43}
.check.caution{background:#fff7e5;color:#805000}
.review-note{margin:5px 0}
.check:has(.bad),.thread>p.bad{background:#fff3ed}
.check:has(.group-recovery,.split-recovery){background:#fff9ed;color:#664409}
.group-recovery,.split-recovery{display:grid;gap:8px;line-height:1.55;overflow-wrap:anywhere}
.group-recovery p,.split-recovery p{margin:0}
.split-recovery .split-action{padding-top:8px;border-top:1px solid #e6d9bc}
.split-recovery small{font-size:12px}
.split-recovery .link{justify-self:start;height:auto;padding:0}
.group-recovery button{height:auto;min-height:34px;padding:7px 9px;white-space:normal;text-align:left;line-height:1.5;color:var(--green);background:white;border:1px solid #bad7c8;overflow-wrap:anywhere}
.group-recovery button:hover{background:var(--soft)}
.review-actions{flex-wrap:wrap;gap:5px}
.review-actions button{height:31px;padding:0 7px;font-size:12px}
.assistant .prompt{font-size:12px;height:auto;text-align:left;padding:9px 12px;line-height:1.7;white-space:normal;color:var(--green);border-color:var(--accent-border);border-radius:9px}
.assistant form{border:1px solid #cfd9d4;border-radius:10px;background:white;padding:8px;transition:border-color .14s,box-shadow .14s}
.requirement-hint{display:block;padding:1px 4px 7px;margin-bottom:5px;border-bottom:var(--edge);color:var(--secondary);font-size:12px;line-height:1.55}
.assistant form:focus-within{border-color:var(--green);box-shadow:0 0 0 3px rgba(15,107,72,.11)}
.assistant form textarea,.assistant form textarea:focus{border:0;padding:3px 4px;box-shadow:none;outline:none;resize:none}
.composer-foot{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap;padding-top:4px}
.composer-foot small{font-size:11px;color:var(--muted)}
.assistant form button{height:30px;padding:0 12px;font-size:12px}
.assistant form .retry{color:var(--green);border-color:var(--accent-border);background:var(--soft)}
.assistant form .edit-last{justify-self:start;padding:0 4px;height:auto;font-size:12px}
.thread .bad{color:#a3381c}
.candidate{margin:auto;width:min(1360px,95vw);max-height:92vh;padding:18px;border:0;border-radius:12px;box-shadow:0 18px 60px rgba(16,32,25,.2);color:var(--ink)}
.candidate :deep(.viewport){height:clamp(180px,calc(92dvh - 208px),740px);max-height:none;min-height:0}
.candidate .row{padding-bottom:12px;border-bottom:var(--edge);margin-bottom:14px}
.candidate::backdrop{background:#10271c66;backdrop-filter:blur(3px)}
@media(min-width:1051px){
  .assistant{position:sticky;top:46px;max-height:calc(100vh - 60px);overflow-y:auto}
}
@media(max-width:1050px){
  .assistant.show-panel{max-height:min(78dvh,860px);scroll-margin-top:90px}
}
</style>
