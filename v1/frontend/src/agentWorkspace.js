export function referenceProblem(file){
  if(!file)return ''
  const limit=/\.xlsx$/i.test(file.name)?20:/\.zip$/i.test(file.name)?50:0
  return limit&&file.size>0&&file.size<=limit*1024*1024?'':'请选择非空的 .xlsx（≤ 20 MB）或 .zip（≤ 50 MB）'
}
export function traceLine(step){
  return ({done:'✓',error:'!',running:'…'}[step.status]||'·')+' '+step.title+(step.summary?' · '+step.summary:'')
}
export function traceSummary(trace,verified){
  const trials=trace.filter(s=>s.tool==='test_plan')
  const failures=trials.filter(s=>s.status==='error').length
  const title='核验过程（'+trace.length+' 步）'
  if(!failures)return title
  if(!verified)return '已试算 '+trials.length+' 次 · 查看核验过程'
  return trials.at(-1)?.status==='done'?'已自动修正并复核 · 查看 '+trials.length+' 次试算':'沿用已通过的方案 · 查看核验过程'
}

// Only a newly imported layout can replace its default outputs. Instructions
// are editable without turning a new design into an existing-template edit.
export function isFreshImport(plan,initialPlan){
  if(!initialPlan||plan.steps?.length||plan.bindings?.length||plan.split||plan.serialRule)return false
  const {instructions:before,assistantRules:oldRules,...initial}=JSON.parse(initialPlan)
  const {instructions:after,assistantRules:newRules,...current}=plan
  return JSON.stringify(initial)===JSON.stringify(current)
}

// Keep the last committed dialogue separate from the pending request. A failed
// answer, an interrupted stream or a local trial error must not change history.
export function requestHistory(messages,card){
  const history=messages.slice(-16)
  if(card?.questions.length&&history.at(-1)?.role==='assistant'){
    const prompts=card.questions.map((q,i)=>(i+1)+'. '+q.question+' '+(q.options||[]).join(' / '))
    history[history.length-1]={...history.at(-1),content:[card.message,...prompts].join('\n')}
  }
  return history
}

export function assistantError(error){
  if(error.status===400||error.status===401)return error.message
  if(error.status===403)return '工作区或授权已失效。请重新提交，若仍失败请检查权限或重新登录。'
  const status=error.status?'（HTTP '+error.status+'）':''
  return '助手连接失败'+status+'。可以继续手动配置，或稍后重试。'
}
