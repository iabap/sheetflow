import {functions,operations} from './flow.js'

const field=name=>name?'「'+name+'」':'未选列'
const value=v=>v==null||v===''?'空值':'“'+v+'”'
const fields=names=>names?.map(field).join('、')||'未选列'
const list=names=>names?.length>2?fields(names.slice(0,2))+'等 '+names.length+' 列':fields(names)
const show=(title,summary,...details)=>({title,summary,details:details.filter(Boolean)})

// DesignProjection assigns temporary names to generated steps. Keep their IDs
// intact for editing and locking, and use the real columns for display.
export function tableLabel(name,plan){
  if(!name)return '未选表'
  const match=/^S([1-9]\d*)(?: · (分组键非空|条件列 \d+))?$/.exec(name)
  if(!match||plan.sources?.some(s=>s.name===name))return name
  const source=plan.sources?.[Number(match[1])-1]?.name
  if(!source)return name
  if(!match[2])return source
  const step=plan.steps?.find(s=>s.name===name)
  if(step?.op==='filter'&&step.fn==='notEmpty'&&step.field)return source+' · 筛选'+step.field
  if(step?.op==='formula'&&step.as)return source+' · 计算'+step.as
  return source+' · '+match[2]
}

function condition(s){
  const left=field(s.field)
  if(s.fn==='empty'||s.fn==='notEmpty')return left+functions[s.fn]
  if(s.constant&&(s.fn==='in'||s.fn==='notIn')){
    const choices=String(s.arg??'').split(/[,，]/).map(v=>v.trim()).filter(Boolean)
    if(!choices.length)return left+'符合条件（待填写比较值）'
    return left+(s.fn==='in'?'是':'不属于')+choices.map(value).join(s.fn==='in'?'或':'、')
  }
  return left+(functions[s.fn]||'待比较')+(s.constant?value(s.arg):field(s.arg))
}

// Only translate the exact conditional formulas produced by DesignProjection.
// Keep the formula itself available even when its meaning can be summarized.
function conditionalFormula(expression){
  const parts=/^=?IF\((.+),\[([^\[\]"]+)\],0\)$/.exec(expression)
  if(!parts)return ''
  let [,check,take]=parts
  const blank=/^LEN\(TRIM\(\[([^\[\]"]+)\]&""\)\)([=>])0$/.exec(check)
  if(blank)return field(blank[1])+(blank[2]==='='?'为空':'有值')+'时取'+field(take)+'，否则计 0'
  const negative=check.startsWith('NOT(')&&check.endsWith(')')
  if(negative)check=check.slice(4,-1)
  const multiple=check.startsWith('OR(')&&check.endsWith(')')
  if(multiple)check=check.slice(3,-1)
  const tests=[...check.matchAll(/EXACT\(\[([^\[\]"]+)\]&"","((?:[^"]|"")*)"\)/g)]
  if(!tests.length||(!multiple&&tests.length>1)||tests.some(t=>t[1]!==tests[0][1])||
     tests.map(t=>t[0]).join(',')!==check)return ''
  const values=tests.map(t=>value(t[2].replaceAll('""','"')))
  return field(tests[0][1])+(negative?'不属于':'是')+values.join(negative?'、':'或')+'时取'+field(take)+'，否则计 0'
}

function metric(m){
  if(m.fn==='count')return '统计行数，写入'+field(m.as)
  const action={sum:'求和',first:'取首个非空值',max:'取最大值',min:'取最小值',avg:'取平均值'}[m.fn]
  return field(m.field)+(action||'待选择汇总方式')+(m.as!==m.field?'，写入'+field(m.as):'')
}
function columns(title,input,cols){
  if(!cols?.length)return show(title,'取'+input+'的全部列')
  const mapping=cols.map(c=>field(c.field)+(c.as?.trim()&&c.as!==c.field?' 改名为 '+field(c.as):''))
  if(cols.length<=2)return show(title,'从'+input+'取'+mapping.join('、'))
  return show(title,'从'+input+'取'+list(cols.map(c=>c.field)),...mapping)
}

function stepText(s,plan){
  const title=tableLabel(s.name,plan)
  const input=field(tableLabel(s.input,plan)),right=field(tableLabel(s.right,plan))
  const from='数据取自'+input
  const keys=s.keys||[],match=s.match||[]
  const group=keys.length?'按'+list(keys)+'分组':'全表'
  const allKeys=keys.length>2?'分组列为'+fields(keys):''
  const col=field(s.field),target=field(s.as)
  switch(s.op){
    case 'filter':return show(title,'只保留'+condition(s)+'的行',from)
    case 'if':return show(title,condition(s)+'时，'+target+'填'+value(s.yes)+'，否则填'+value(s.no),from)
    case 'calc':{
      const other=s.constant?value(s.arg):field(s.arg)
      const text=s.fn==='coalesce'?col+'为空时改用'+other:
        s.fn==='concat'?'依次拼接'+col+'和'+other:col+(functions[s.fn]||'待计算')+other
      return show(title,target+' = '+text,from,s.fn==='div'?'除法结果四舍五入至小数点后 6 位':'')
    }
    case 'formula':{
      const text=conditionalFormula(s.arg)
      return show(title,text||'逐行计算'+target,from,text?'结果写入'+target:'',s.arg?'原公式 '+s.arg:'尚未填写公式')
    }
    case 'sort':return show(title,'按'+col+(functions[s.fn]||'排序'),from,
      (s.fn?.startsWith('num')?'识别为日期时按日期排序。':'')+'空值排在最后，相同值沿用原顺序。')
    case 'dedup':return show(title,list(keys)+'相同时只保留'+(s.fn==='last'?'最后一行':'第一行'),from,keys.length>2?'去重依据为'+fields(keys):'')
    case 'group':{
      const metrics=(s.metrics||[]).map(metric)
      return show(title,group+'汇总'+(metrics.length===1?'，'+metrics[0]:' '+metrics.length+' 项'),from,allKeys,...(metrics.length>1?metrics:[]))
    }
    case 'join':{
      const mode=s.fn||'oneToOne'
      const single=keys.length===1
      const how=single?'用'+input+'的'+field(keys[0])+'匹配'+right+'的'+field(match[0]):
        input+'与'+right+'按 '+keys.length+' 个条件匹配'
      const pairs=single?[]:keys.map((k,i)=>field(k)+' 对应 '+field(match[i]))
      return show(title,how,...pairs,(functions[mode]||'')+'匹配，保留'+input+'的全部行。没有匹配时，补充的列留空。',
        ['oneToMany','manyToMany'].includes(mode)?'同一条记录可能出现多次，汇总金额前请核对。':'')
    }
    case 'append':return show(title,'将'+right+'追加到'+input+'末尾','两表按相同列名对齐，保留全部行。')
    case 'select':return columns(title,input,s.metrics)
    case 'subtotal':return show(title,'按'+keys.map(field).join(' → ')+'逐层小计',from,
      '每层只对原始明细的'+fields(match)+'求和，小计文字写入'+col+'。')
    case 'ledger':
      if(s.fn==='columns')return show(title,group+'，逐笔计算余额并加小计',from,allKeys,
        '借方取'+col+'，贷方取'+field(match[0])+'。保留负数，空白按零处理。余额等于上笔余额加借方减贷方。')
      return show(title,group+'，逐笔累计'+col+'并加小计',from,allKeys,
      '按原顺序把非负数记入借方，负数取绝对值记入贷方。滚动余额为累计借方减去累计贷方。',
      '每组末尾新增一行，小计文字写入'+field(s.arg)+'。')
    case 'reconcile':return show(title,'清理流水后按客户和合同匹配，按'+field(match[2])+'分配',
      s.fn==='fallback'?'仅当整组都没有匹配时，保留该组客户的全部有效流水。同一笔可能出现在多组。':'只保留匹配到合同的流水。',
      '流水取自'+input+'，底稿取自'+right+'。'+field(keys[0])+'对应'+field(match[0])+'，'+field(keys[1])+'对应'+field(match[1])+'。',
      '流水合同号为空时，从'+field(s.arg)+'查找唯一合同号。把'+field(match[2])+'写入'+target+'。',
      '按客户核对'+col+'，清理净额为零的 SA 重分类、清账和空摘要凭证组，以及符合条件的反记账对和提前开票税金调整。',
      '科目、凭证类型、编号、日期和反记账标志依次取自'+fields(keys.slice(2))+'。本步不限定科目和截止日期。')
    default:return show(title,operations[s.op]||'请查看步骤设置',from)
  }
}

export function ruleText(rule,plan){
  const table=name=>field(tableLabel(name,plan))
  const split=plan.split
  if(rule.type==='split'&&split){
    const links=Object.entries(split.keys||{}).filter(([name])=>name!==split.input)
    return show('分文件','按'+table(split.input)+'的'+field(split.field)+'分组，每组生成一份文件',
      ...links.map(([name,key])=>table(name)+'用'+field(key)+'匹配'+field(split.field)))
  }
  if(rule.type==='pattern'&&split)return show('文件名',rule.text,
    /\{分组(?::\d+)?\}/.test(rule.text)?'分组取自'+field(split.field):'',
    /\{序号(?::\d+)?\}/.test(rule.text)?'序号从 1 开始，默认补齐 3 位。':'',
    '引用的列在同一组中必须有唯一非空值。重名时自动添加数字后缀。')
  if(rule.type==='step'){
    const step=plan.steps?.find(s=>s.name===rule.name)
    if(step)return stepText(step,plan)
  }
  if(rule.type==='output'){
    const output=plan.outputs?.find(o=>o.sheet===rule.name)
    if(output)return columns(output.sheet,table(output.input),output.columns)
  }
  if(rule.type==='binding'){
    const mark=plan.bindings?.find(b=>b.sheet===rule.name&&b.cell===rule.cell)
    if(mark){
      const input=table(mark.input),column=field(mark.field)
      const summary={
        first:'取'+input+'第一行的'+column,
        rows:'逐行填入'+input+'的'+column,
        sum:'合计'+input+'的'+column,
        count:'统计'+input+'的行数',
        serial:mark.field?'在流水号前加'+value(mark.field):'填入流水号'
      }[mark.mode]
      if(summary)return show(rule.title,summary)
    }
  }
  return show(rule.title,rule.text)
}
