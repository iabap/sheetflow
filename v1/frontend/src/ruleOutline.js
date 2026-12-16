import {operations} from './flow.js'

// The stored record and the model's confirmed list still need the exact
// question. Only the display separates it from the answer.
export function noteText(raw,sources=[],sheets=[]){
  const pair=raw.match(/^(.+?[？?])\s+([\s\S]+)$/u)
  if(!pair)return {raw,topic:'',question:'',answer:raw,text:raw}
  const [,question,answer]=pair
  const names=value=>value.replace(/(?<![\w$「“])([SP])([1-9]\d*)(?![\w!」”])/g,(id,kind,n,index)=>{
    const list=kind==='S'?sources:sheets
    const name=list[Number(n)-1]
    if(!name||list.includes(id))return id
    const after=value.slice(index+id.length)
    if(!/^\s*(?:的|「|表|中|页|按|与|里|匹配|作为|分组)/.test(after)&&
      !/(?:源表|数据源|工作表|匹配|关联|取自|来自|使用|连接)\s*$/.test(value.slice(0,index)))return id
    return '「'+name+'」'+(/^\s*「/.test(after)?'的':'')
  })
  const last=question.slice(0,-1).split(/[。；！\n]/).filter(Boolean).at(-1)?.trim()||question
  const sheet=sheets.find(s=>s&&(last.startsWith(s+'页')||last.startsWith('「'+s+'」')||last.startsWith(s+'表')))
  const fields=[...last.matchAll(/「([^」]+)」/g)].map(m=>m[1]).filter(v=>v!==sheet)
  // Short context is vital for answers like “留空”. Don't guess the user's
  // intent from field names, or pick one of several alternatives in the question.
  const topic=sheet&&fields.length?[sheet,...fields].join(' · '):names(last)
  return {raw,topic,question,answer,text:names(answer)}
}

export function ruleGroups(items,plan,sheets=[]){
  const groups=new Map()
  function group(id,label,icon,unit){
    if(!groups.has(id))groups.set(id,{id,label,icon,unit,items:[]})
    return groups.get(id)
  }
  let step=0
  for(const item of items){
    const r=item.rule
    if(r.type==='binding'){
      group('bind:'+r.name,r.name,'sources','处填表位置').items.push(item)
    }else if(r.type==='step'){
      group('steps','数据处理','graph','步').items.push({...item,position:++step})
    }else if(r.type==='output'){
      group('outputs',sheets.length?'试算用的输出表':'输出工作表','sources','张表').items.push(item)
    }else{
      group('files','分文件与命名','outputs','项').items.push(item)
    }
  }
  const steps=new Map((plan.steps||[]).map(s=>[s.name,operations[s.op]]))
  const columns=new Map((plan.bindings||[]).map(b=>[JSON.stringify([b.sheet,b.cell]),
    b.mode==='serial'?'流水号':b.mode==='count'?'行数':b.field]))
  const order=id=>id==='files'?-3:id==='steps'?-2:id==='outputs'?sheets.length+1:
    sheets.includes(id.slice(5))?sheets.indexOf(id.slice(5)):sheets.length
  return [...groups.values()].sort((a,b)=>order(a.id)-order(b.id)).map(g=>{
    let hint
    if(g.id==='files')hint=plan.split?.field?'按「'+plan.split.field+'」每组生成一份文件':g.items[0].summary
    else {
      const labels=g.items.map(({rule})=>rule.type==='step'?steps.get(rule.name)||rule.name:
        rule.type==='binding'?columns.get(JSON.stringify([rule.name,rule.cell]))||rule.cell:rule.name)
      const unique=[...new Set(labels)]
      const limit=g.id==='steps'?3:4
      hint=unique.slice(0,limit).join('、')+(unique.length>limit?'…':'')
    }
    return {...g,hint}
  })
}
