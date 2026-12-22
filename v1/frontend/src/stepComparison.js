import {functions} from './flow.js'

const numbered=rows=>rows.map((_,i)=>i)
const complete=stage=>stage.count===stage.rows.length
export const valueAt=(stage,row,field)=>stage.rows[row]?.values[stage.fields.indexOf(field)]

// Use the ordered source coordinates as well as values. A subtotal and an
// original record can have identical amounts, or even identical origins.
const signature=line=>JSON.stringify([line.values,line.originCount,line.origins])

// A filter preserves input order. Even if both samples are truncated, the
// first N input records that survive must appear in the first N output rows.
// If identical copies survive, don't pick an arbitrary duplicate to cross out.
export function excludedRows(input,output){
  const retained=new Set(output.rows.map(signature))
  return numbered(input.rows).filter(i=>(complete(output)||i<output.rows.length)&&!retained.has(signature(input.rows[i])))
}

// Indexes are local to the upstream stage, never worksheet row numbers.
// A missing/ambiguous match must not jump to a different record.
export function upstreamRows(step,stages,row,inputName=step.input){
  const input=stages.find(s=>s.name===inputName)
  const output=stages.find(s=>s.name===step.name)
  if(!input||!output?.rows[row]||![step.input,step.right].includes(inputName))return []
  const {op}=step
  if(['calc','if','formula','select'].includes(op))return input.rows[row]?[row]:[]
  if(op==='append'){
    const offset=inputName===step.input?0:stages.find(s=>s.name===step.input)?.count
    return input.rows[row-offset]?[row-offset]:[]
  }
  if(['group','join','ledger'].includes(op)){
    const keys=step.keys||[]
    const match=inputName===step.input?keys:step.match
    if(!match||keys.length!==match.length||keys.some((key,k)=>!output.fields.includes(key)||!input.fields.includes(match[k])))return []
    const indexes=numbered(input.rows).filter(i=>keys.every((key,k)=>valueAt(input,i,match[k])===valueAt(output,row,key)))
    if(op==='group')return indexes
    if(op==='ledger'){
      // The engine preserves movement order within each group. Only its
      // subtotal row has no signed amount, and it does not consume an input.
      const n=output.rows.slice(0,row).filter((_,i)=>keys.every(key=>valueAt(output,i,key)===valueAt(output,row,key))).length
      if(step.fn==='columns'?indexes.length===n:valueAt(output,row,step.field)==='')return indexes.length===n?indexes:[]
      return indexes[n]===undefined?[]:[indexes[n]]
    }
    // A join may repeat either table. Only a unique key on a complete
    // side identifies a specific row without additional provenance.
    return complete(input)&&indexes.length===1?indexes:[]
  }
  if(complete(input)&&['sort','filter','dedup'].includes(op)){
    const key=signature(output.rows[row])
    const indexes=numbered(input.rows).filter(i=>signature(input.rows[i])===key)
    return indexes.length===1?indexes:[]
  }
  return []
}

export function changeSummary(step,left,output){
  const removed=left.count-output.count
  switch(step.op){
    case 'filter': return '筛除 '+removed+' 行'
    case 'dedup': return '去除 '+removed+' 行重复记录'
    case 'group': return '汇总为 '+output.count+' 组'
    case 'ledger':
    case 'subtotal': return '新增 '+(-removed)+' 行小计'
    case 'join': return removed<0?'左表展开后增加 '+(-removed)+' 行':'保留全部左表记录'
    case 'append': return '按列名对齐，保留两表全部记录'
    case 'reconcile': return '清理流水并匹配合同'
    case 'sort': return '按「'+step.field+'」'+functions[step.fn]
    case 'select': return left.fields.length+' 列 → '+output.fields.length+' 列'
    default: return '新增列「'+step.as+'」'
  }
}

// Presentation only. Preserve the server's decimal precision and leave
// identifiers, formulas and dates alone.
export function amount(value){
  return String(value??'').replace(/^([+-]?)([1-9]\d{3,})(\.\d+)?$/,(_,sign,integer,fraction)=>
    sign+integer.replace(/\B(?=(\d{3})+(?!\d))/g,',')+(fraction||''))
}

const operators={add:'+',sub:'−',mul:'×',div:'÷'}
export function calculation(step,input,output,row){
  if(step.op==='ledger'){
    const part=label=>({label,value:amount(valueAt(output,row,label))})
    const value=part('滚动余额').value
    const subtotal=step.fn==='columns'?valueAt(output,row,step.arg)===valueAt(output,row,step.keys.at(-1))+(step.as||' 小计'):valueAt(output,row,step.field)===''
    if(subtotal)return {terms:[part('借方'),part('贷方')],operator:'−',equals:'=',label:'本组余额',value}
    const continuation=row>0&&step.keys.every(k=>valueAt(output,row-1,k)===valueAt(output,row,k))
    const previous=continuation?valueAt(output,row-1,'滚动余额'):'0'
    if(step.fn==='columns')return {terms:[{label:'上笔余额',value:amount(previous)},{...part('借方'),field:step.field,operator:'+'},{...part('贷方'),field:step.match[0],operator:'−'}],equals:'=',label:'滚动余额',value}
    const credit=valueAt(output,row,'贷方')!==''
    const terms=[{label:'上笔余额',value:amount(previous)},{...part(credit?'贷方':'借方'),field:step.field}]
    return {terms,operator:credit?'−':'+',equals:'=',label:'滚动余额',value}
  }
  const numeric=step.op==='calc'&&Object.hasOwn(operators,step.fn)
  const format=value=>numeric?amount(value):value
  const term=field=>({label:field,field,value:format(valueAt(input,row,field))})
  let terms=[]
  if(step.op==='formula'){
    // Match the engine's bracket syntax, excluding quoted Excel literals.
    const names=new Set()
    for(const m of step.arg.matchAll(/"(?:[^"]|"")*"|\[([^\[\]]+)\]/g))if(m[1])names.add(m[1])
    terms=[...names].map(term)
  }else{
    terms=[term(step.field)]
    if(!['empty','notEmpty'].includes(step.fn))terms.push(step.constant?{label:'固定值',value:format(step.arg)}:term(step.arg))
  }
  return {terms,operator:numeric?operators[step.fn]:functions[step.fn],equals:numeric?'=':'→',
    label:step.as,value:format(valueAt(output,row,step.as))}
}
