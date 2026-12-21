export function referenceProblem(file){
  if(!file)return ''
  const limit=/\.xlsx$/i.test(file.name)?20:/\.zip$/i.test(file.name)?50:0
  return limit&&file.size>0&&file.size<=limit*1024*1024?'':'请选择非空的 .xlsx（≤ 20 MB）或 .zip（≤ 50 MB）'
}
// Old servers may still include a model repair instruction in a failed trial.
export function trialMessage(raw){
  const text=String(raw||'').trim()
  if(/DIVISION_BY_ZERO/.test(text))return '除数为零，请核对分母并说明零值的处理规则。'
  if(/INVALID_DATE/.test(text))return '日期列含无效日期，请核对取值列和日期格式。'
  if(/FORMULA_(?:UNSUPPORTED|CALC_ERROR|MISSING_COLUMN)/.test(text))return '公式无法计算，请核对引用列和计算规则。'
  if(/JOIN_CONFIRMATION/.test(text))return '多对多关联会重复明细，请核对各组的分配规则。'
  if(/JOIN_(?:RIGHT_DUPLICATE|RIGHT_EMPTY|LEFT_DUPLICATE)/.test(text))return '关联键为空或存在重复匹配，请核对两侧关联列和匹配方式。'
  if(/(?:GROUP_)?INVALID_NUMBER:/.test(text)){
    if(/(?:比较值|固定值)不是有效数字/.test(text))return '计算或比较使用的固定值不是有效数字，请核对数值和运算方式。'
    return /其中可清理/.test(text)?'数值列中有格式异常，请核对原表或开启数值格式清理。':'数值列中有空白或非数字，请核对原表并说明这些记录应如何处理。'
  }
  if(/SPLIT_EMPTY|不要将其他表的列名加入本表/.test(text))return '有些行的分组列为空。请检查表尾合计行和两表未匹配的记录，再说明这些行应如何处理。'
  if(/SPLIT_UNMATCHED_GROUP/.test(text))return '有些明细在主表中找不到对应分组，请核对两表用于匹配的列。'
  if(/SPLIT_KEYS|split\.(?:keys|input)/.test(text))return '请说明每张表分别用哪一列匹配分组。'
  if(/(?:steps|bindings|outputs)\[\d+\]\.|含格式以外的属性/.test(text))return '助手生成的步骤不完整，请重试或分步补充要求。'
  return text.replace(/^(?:[A-Z]+_)+[A-Z0-9]+:\s*/,'')
}
const toolTitles={
  inspect_column_profile:'检查列类型与空值',inspect_key_relationship:'核对关联键匹配率',
  inspect_template_sheet:'检查模板工作表',dry_run_steps:'试算加工步骤',
  reflect:'复核试算质量',backtrack:'回退修正加工步骤'
}
export function traceLine(step){
  const icon={done:'✓',error:'!',running:'…'}[step.status]||'·'
  const round=step.round>0?'第 '+step.round+' 轮 · ':''
  const summary=step.status==='error'?trialMessage(step.summary):step.summary
  return icon+' '+round+(step.title||toolTitles[step.tool]||'核验')+(summary?' · '+summary:'')
}
export function traceSummary(trace,verified){
  const trials=trace.filter(s=>s.tool==='test_plan')
  const failures=trials.filter(s=>s.status==='error').length
  const counts=[]
  const rounds=new Set(trace.map(s=>s.round).filter(n=>n>0)).size
  if(rounds>1)counts.push(rounds+' 轮调用')
  for(const [tool,label] of [['dry_run_steps','加工试算'],['reflect','复核'],['backtrack','回退']]){
    const n=trace.filter(s=>s.tool===tool).length
    if(n)counts.push(label+' '+n+' 次')
  }
  let title='核验过程（'+trace.length+' 步）'
  if(failures){
    if(!verified)title='已试算 '+trials.length+' 次 · 查看核验过程'
    else title=trials.at(-1)?.status==='done'?'已自动修正并复核 · 查看 '+trials.length+' 次试算':'沿用已通过的方案 · 查看核验过程'
  }
  return [title,...counts].join(' · ')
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
