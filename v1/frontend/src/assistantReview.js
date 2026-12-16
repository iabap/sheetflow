import {description,modes,reviewChanges} from './flow.js'

// The engine uses the same plan whether the rule drawer is open, locked or hidden.
export function calculationPlan(plan){
  const {assistantRules,...calculation}=plan
  return calculation
}

// Notes and model instructions are not inputs to the Excel engine.
export function executionKey(plan){
  const {instructions,...body}=calculationPlan(plan)
  return JSON.stringify(body)
}
const equal=(a,b)=>JSON.stringify(a)===JSON.stringify(b)
export const keyOf=({type,name,cell})=>JSON.stringify([type,name,cell])
export const targetOf=({type,name,cell})=>({type,...(name?{name}:{}),...(cell?{cell}:{})})
export const sameTarget=(a,b)=>keyOf(a)===keyOf(b)
export const titleFor=r=>({source:'数据源「'+r.name+'」',step:'加工步骤「'+r.name+'」',output:'输出表「'+r.name+'」',binding:'「'+r.name+'」'+r.cell+' 的标注',split:'分文件规则',pattern:'文件命名规则'})[r.type]
export function effectiveRules(plan){
  const rules=[]
  const s=plan.split
  if(s){
    rules.push({type:'split',title:'分文件',text:'按 '+s.input+' 的「'+s.field+'」分别生成'+Object.entries(s.keys||{}).map(([k,f])=>'，'+k+' 对应「'+f+'」').join('')})
    rules.push({type:'pattern',title:'文件名',text:(s.pattern?.trim()||'{序号}_{分组}').replace(/\.xlsx$/i,'')+'.xlsx'})
  }
  for(const step of plan.steps||[])rules.push({type:'step',name:step.name,title:step.name,text:description(step)})
  for(const o of plan.outputs||[])rules.push({type:'output',name:o.sheet,title:'输出 · '+o.sheet,text:description(o)})
  for(const b of plan.bindings||[])rules.push({type:'binding',name:b.sheet,cell:b.cell,title:b.sheet+' · '+b.cell,
    text:b.mode==='serial'?'流水号 · '+(b.field||'无前缀'):b.input+' 的「'+b.field+'」'+(modes[b.mode]||'')})
  return rules
}
function splitScope(s){
  if(!s)return null
  return [s.input,s.field,Object.entries(s.keys||{}).sort(([a],[b])=>a.localeCompare(b)),s.serialRule||'']
}
export function changeSet(before,after){
  const {changed}=reviewChanges(before,after)
  const changes=[]
  const add=(type,name,cell,action='修改')=>changes.push({type,name,cell,action})
  if(!equal(splitScope(before.split),splitScope(after.split)))add('split')
  const pattern=s=>s?(s.pattern?.trim()||'{序号}_{分组}'):null
  if(pattern(before.split)!==pattern(after.split))add('pattern')
  for(const [list,type] of [['sources','source'],['steps','step'],['outputs','output'],['bindings','binding']]){
    const id=item=>keyOf({type,name:item.name||item.sheet,cell:item.cell})
    const original=new Set((before[list]||[]).map(id)),next=new Set((after[list]||[]).map(id))
    for(const row of changed[list])add(type,row.name||row.sheet,row.cell,original.has(id(row))?'修改':'新增')
    for(const row of before[list]||[])if(!next.has(id(row)))add(type,row.name||row.sheet,row.cell,'移除')
    if(list!=='bindings'){
      const nameOf=s=>s.name||s.sheet
      const kept=(before[list]||[]).filter(s=>next.has(id(s))).map(nameOf)
      const reordered=(after[list]||[]).filter(s=>original.has(id(s))).map(nameOf)
      for(const [i,name] of reordered.entries())if(kept[i]!==name&&!changes.some(c=>c.type===type&&c.name===name))add(type,name,undefined,'调序')
    }
  }
  return changes
}

// Locks include the inputs feeding a calculation. A changed filter must not
// slip through a locked aggregate just because the aggregate itself is identical.
export function protectedConflict(before,after,locks=[],only){
  if(!locks.length&&!only)return ''
  const changes=changeSet(before,after)
  const steps=new Map((before.steps||[]).map(s=>[s.name,s]))
  const rows=new Map((before.bindings||[]).map(b=>[keyOf({type:'binding',name:b.sheet,cell:b.cell}),b]))
  const modified=new Set(changes.filter(c=>['step','source'].includes(c.type)&&c.action!=='调序').map(c=>c.name))
  for(const lock of locks){
    const visited=new Set()
    function affected(input){
      if(!input||visited.has(input))return false
      visited.add(input)
      const step=steps.get(input)
      return modified.has(input)||!!step&&(affected(step.input)||['join','append','reconcile'].includes(step.op)&&affected(step.right))
    }
    const destination=lock.type==='binding'?rows.get(keyOf(lock)):lock.type==='output'?before.outputs.find(o=>o.sheet===lock.name):null
    const serial=destination?.mode==='serial'
    const input=destination?.input
    const scope=plan=>{
      const s=plan.split
      return [s?.input,s?.field,!serial&&s&&s.input!==input?s.keys?.[input]||s.field:null,
        serial?(s?s.serialRule:plan.serialRule)||null:null]
    }
    const range=destination&&(!equal(scope(before),scope(after))||affected(before.split?.input)||!serial&&affected(input))
    const upstream=lock.type==='step'&&affected(lock.name)||lock.type==='split'&&
      (affected(before.split?.input)||Object.keys(before.split?.keys||{}).some(affected))
    if(changes.some(c=>sameTarget(c,lock))||range||upstream)return titleFor(lock)+'已锁定，本次会改变它或它的取数范围。请先在「处理规则」中解锁。'
  }
  const extra=only&&changes.find(c=>!sameTarget(c,only)||c.action==='调序')
  return extra?'本次只修改'+titleFor(only)+'，建议还改动了'+titleFor(extra)+'。请重新说明，或取消单项限制。':''
}

export function trialSummary(trial){
  if(!trial||trial.error)return null
  const files=trial.files||[]
  return {report:trial.report,files:files.map(({key,name})=>({key,name})),outputs:trial.outputs?.map(o=>({name:o.name,count:o.count}))}
}
export function impact(before,after,oldTrial,newTrial){
  const changes=changeSet(before,after)
  const naming=changes.length===1&&changes[0].type==='pattern'
  const totals=[['step','加工步骤'],['output','输出表'],['binding','单元格标注']]
    .map(([type,title])=>({title,count:changes.filter(c=>c.type===type).length}))
  const files=oldTrial?.files||[],suggested=newTrial?.files||[]
  const previous=new Map(files.map(f=>[f.key,f.name]))
  const examples=[],seen=new Set()
  let renamed=0
  for(const f of suggested){
    const old=previous.get(f.key)
    seen.add(f.key)
    if(old===f.name)continue
    if(old)renamed++
    if(examples.length<3)examples.push({key:f.key,old,name:f.name})
  }
  const removed=files.filter(f=>!seen.has(f.key)).length
  const metrics=[]
  for(const [field,title] of [['fileCount','生成文件'],['detailRows','明细行'],['subtotalRows','小计行'],['emptyDetailFiles','空明细文件']]){
    const a=oldTrial?.report?.[field],b=newTrial?.report?.[field]
    if(a!=null&&b!=null)metrics.push({title,before:a,after:b})
  }
  const oldChecks=oldTrial?.report?.checks||[]
  const amounts=[]
  for(const check of newTrial?.report?.checks||[]){
    const old=oldChecks.filter(c=>c.label===check.label)
    if(old.length===1&&newTrial.report.checks.filter(c=>c.label===check.label).length===1&&old[0].after!=null&&check.after!=null)
      amounts.push({title:check.label,before:old[0].after,after:check.after})
  }
  return {naming,changes,totals,metrics,amounts,examples,renamed,removed,
    added:suggested.length-renamed-suggested.filter(f=>previous.get(f.key)===f.name).length,
    hasBaseline:!!oldTrial}
}

export function reviewRoute({mode='auto',primary,advanced,plan,text,reference,retry}){
  const naming=!!plan.split&&/文件名|命名/.test(text)&&!/筛选|汇总|合并|关联|匹配|计算|小计/.test(text)
  const complex=reference||retry||!naming&&(text.length>320||plan.steps?.length>=8||
    plan.sources?.length>1&&/合并|关联|匹配|汇总|抵消|清账|去重|分摊|交叉/.test(text))
  const deep=mode==='deep'||mode==='auto'&&!!complex
  return {deep,modelReview:deep&&(!!advanced||mode==='deep'),modelId:deep&&advanced?advanced:primary,reason:mode!=='auto'?'手动选择':reference?'有参考成品':retry?'上次未通过':deep?'多步加工或跨表规则':naming?'文件命名':'常规修改'}
}
