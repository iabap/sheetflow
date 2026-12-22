import {retainedDecisions} from './decisionHistory.js'

export const operations={
  formula:'Excel 公式',subtotal:'多层分组小计',sort:'排序',dedup:'去重',ledger:'流水余额与小计',reconcile:'清理流水与合同匹配',
  ffill:'向下填充空白',pivot:'交叉透视',unpivot:'逆透视',
  group:'分组汇总',join:'关联两表',filter:'筛选行',calc:'计算列',if:'条件分类',append:'纵向追加',select:'选列与改名'
}
export const functions={
  oneToOne:'一对一',oneToMany:'一对多',manyToOne:'多对一',manyToMany:'多对多',asc:'文本升序',desc:'文本降序',numAsc:'数值升序',numDesc:'数值降序',first:'首个非空值',last:'保留末行',
  all:'保留空白',nonEmpty:'跳过空白',
  sum:'求和',max:'最大值',min:'最小值',avg:'平均值',count:'计数',
  add:'加',sub:'减',mul:'乘',div:'除',concat:'拼接',coalesce:'为空时填入',
  eq:'等于',ne:'不等于',in:'属于任一值',notIn:'不属于任一值',contains:'包含',gt:'大于',gte:'大于等于',lt:'小于',lte:'小于等于',empty:'为空',notEmpty:'不为空'
}
export const sections={sources:'数据源',steps:'加工步骤',outputs:'输出表'}
export const source=name=>({name,sheet:'',header:1})
export const output=(sheet,input)=>({sheet,input,columns:[]})
export const clone=value=>JSON.parse(JSON.stringify(value))
export const blank=()=>({instructions:'',sources:[source('数据源 1')],steps:[],outputs:[output('结果','数据源 1')]})
export const masterGoal=`请用这两份表按 master.xlsx 生成企业往来询证函，每位客户一份。保留已识别的表头，用以下九步处理。
1. 导入底稿只保留合同号非空的行，排除表尾合计，称为“有效底稿”。
2. 对有效底稿做“合同汇总”，按询证函编号、SAP代码、客户名称、合同号分组。合同金额、收款合计、应收账款余额分别求和，已开票金额取最大值（同一合同的开票额会重复）。车间发货日期取首个非空值，全空则留空。沿用这五列原名。
3. 在合同汇总上“计算未开票”，用合同金额减去已开票金额，新增未开票金额。
4、5. 从“计算未开票”分别筛出车间发货日期非空的“已发货合同”和日期为空的“未发货合同”。
6. FBL5N客户明细账只保留“总账科目”属于“1122010020,2204010020”任一值的记录，称为“应收预收科目”。
7. 从应收预收科目保留凭证类型不等于 SA 的行，称为“剔除重分类”。
8. 将剔除重分类后的记录“按凭证日期排序”，升序。
9. 用排序结果“逐合同计算余额”，按客户、付款参考分组，逐笔计算总帐金额，正数记借方、负数记贷方，摘要列用“文本”，每份合同的小计也写在“文本”列。
只输出“合同与开票”和“合同流水”，分别取“计算未开票”和“逐合同计算余额”的全部列。
模板标注共 16 处，保留原公式。
询证函填四个单值。F2 取“计算未开票”首行的询证函编号，B3 取“计算未开票”首行的客户名称。F10 对已发货合同的应收账款余额求和，F12 对未发货合同的应收账款余额求和。
设备报表逐行展开“计算未开票”，A8 合同号，B8 留空，C8 合同金额，D8 收款合计，E8 应收账款余额，F8 已开票金额，G8 未开票金额。
往来明细第 8 行只用“逐合同计算余额”逐行展开。A8 取“凭证日期”，B8 取“文本”。取这一步新增的三列，C8 填“借方”，D8 填“贷方”，E8 填“滚动余额”。
往来明细 E9 填一个合计值，对“剔除重分类”的总帐金额求和。
以“计算未开票”的 SAP代码 分文件，文件名用 {客户名称}_{分组}_询证函。“逐合同计算余额”和“剔除重分类”均用客户列对应 SAP代码。请注意原表的“总账科目”和“总帐金额”用字不同。`
const equipment='计算未开票',ledger='逐合同计算余额'
export const examples={
 master:{
  title:'企业往来询证函',summary:'核对底稿和 SAP 明细账，按客户生成询证函、设备报表和往来明细。',layout:'master',
  files:[[['masterImport','导入底稿']],[['masterFbl5n','FBL5N客户明细账']]],
  plan:{instructions:masterGoal,sources:[{...source('导入底稿'),header:2},source('FBL5N客户明细账')],
    steps:[
      {name:'有效底稿',op:'filter',input:'导入底稿',field:'合同号',fn:'notEmpty',constant:true,arg:''},
      {name:'合同汇总',op:'group',input:'有效底稿',keys:['询证函编号','SAP代码','客户名称','合同号'],
        metrics:[['合同金额','sum'],['收款合计','sum'],['应收账款余额','sum'],['已开票金额','max'],['车间发货日期','first']].map(([field,fn])=>({field,fn,as:field}))},
      {name:equipment,op:'calc',input:'合同汇总',field:'合同金额',fn:'sub',constant:false,arg:'已开票金额',as:'未开票金额'},
      {name:'已发货合同',op:'filter',input:equipment,field:'车间发货日期',fn:'notEmpty',arg:'',constant:true},
      {name:'未发货合同',op:'filter',input:equipment,field:'车间发货日期',fn:'empty',arg:'',constant:true},
      {name:'应收预收科目',op:'filter',input:'FBL5N客户明细账',field:'总账科目',fn:'in',arg:'1122010020,2204010020',constant:true},
      {name:'剔除重分类',op:'filter',input:'应收预收科目',field:'凭证类型',fn:'ne',arg:'SA',constant:true},
      {name:'按凭证日期排序',op:'sort',input:'剔除重分类',field:'凭证日期',fn:'asc'},
      {name:ledger,op:'ledger',input:'按凭证日期排序',keys:['客户','付款参考'],field:'总帐金额',arg:'文本'}
    ],
    outputs:[output('合同与开票',equipment),output('合同流水',ledger)],
    split:{input:equipment,field:'SAP代码',pattern:'{客户名称}_{分组}_询证函',keys:{[ledger]:'客户',剔除重分类:'客户'}},
    bindings:[
      ['询证函','F2',equipment,'询证函编号','first'],['询证函','B3',equipment,'客户名称','first'],
      ['询证函','F10','已发货合同','应收账款余额','sum'],['询证函','F12','未发货合同','应收账款余额','sum'],
      ...['合同号','合同金额','收款合计','应收账款余额','已开票金额','未开票金额'].map((f,i)=>['设备报表','ACDEFG'[i]+'8',equipment,f,'rows']),
      ...['凭证日期','文本','借方','贷方','滚动余额'].map((f,i)=>['往来明细','ABCDE'[i]+'8',ledger,f,'rows']),
      ['往来明细','E9','剔除重分类','总帐金额','sum']
    ].map(([sheet,cell,input,field,mode])=>({sheet,cell,input,field,mode}))
  }
 },
 sales:{
  title:'销售与回款核对',summary:'合并两个月的订单，按客户核对回款',
  files:[[['orders1','一月订单'],['orders2','二月订单']],[['receipts','回款记录']],[['clients','客户名册']]],
  plan:{instructions:'核对客户订单和回款。按客户编号汇总后再关联，重点检查未收款项。',
   sources:['订单','回款','客户名册'].map(source),
   steps:[
    {name:'订单汇总',op:'group',input:'订单',keys:['客户编号'],metrics:[{field:'订单金额',fn:'sum',as:'销售额'}]},
    {name:'回款汇总',op:'group',input:'回款',keys:['客户编号'],metrics:[{field:'收款金额',fn:'sum',as:'已收款'}]},
    {name:'核对回款',op:'join',input:'订单汇总',right:'回款汇总',keys:['客户编号'],match:['客户编号']},
    {name:'补充客户信息',op:'join',input:'核对回款',right:'客户名册',keys:['客户编号'],match:['编码']},
    {name:'计算未收款',op:'calc',input:'补充客户信息',field:'销售额',fn:'sub',arg:'已收款',constant:false,as:'未收款'}
   ],outputs:[output('客户回款表','计算未收款'),output('订单明细','订单')]
  }
 },
 stock:{
  title:'库存补货清单',summary:'筛选低库存商品，计算建议补货量',files:[[['stock','商品库存']]],
  plan:{instructions:'协助采购人员分析库存，只列出低于补货线的商品。',sources:[source('商品')],
   steps:[{name:'库存不足',op:'filter',input:'商品',field:'库存',fn:'lt',arg:'补货线',constant:false},
    {name:'建议补货',op:'calc',input:'库存不足',field:'补货线',fn:'sub',arg:'库存',constant:false,as:'补货数量'}],
   outputs:[output('采购建议','建议补货')]
  }
 }
}

export function newStep(op,name,input,right){
  const step={name,op,input}
  if(op==='formula')return {...step,arg:'',as:name}
  if(op==='ffill')return {...step,keys:[],field:''}
  if(op==='pivot')return {...step,keys:[],field:'',arg:'',fn:'sum',as:''}
  if(op==='unpivot')return {...step,keys:[],match:[],field:'项目',as:'数值',fn:'nonEmpty'}
  if(op==='subtotal')return {...step,keys:[],match:[],field:''}
  if(op==='reconcile')return {...step,right,keys:Array(7).fill(''),match:Array(3).fill(''),field:'',arg:'',as:'归属分组',fn:'matched'}
  if(op==='ledger')return {...step,keys:[],field:'',arg:''}
  if(op==='sort')return {...step,field:'',fn:'numDesc'}
  if(op==='dedup')return {...step,keys:[],fn:'first'}
  if(op==='group')return {...step,keys:[],metrics:[{field:'',as:'合计',fn:'sum'}]}
  if(op==='join')return {...step,right,fn:'oneToOne',keys:[''],match:['']}
  if(op==='append')return {...step,right}
  if(op==='select')return {...step,metrics:[]}
  if(op==='calc')return {...step,field:'',fn:'add',arg:'',constant:false,as:name}
  return {...step,field:'',fn:'eq',constant:true,arg:'',...(op==='if'?{yes:'是',no:'否',as:name}:{})}
}

export function rename(plan,from,to){
  if(!from || from===to)return
  if(plan.split){
    if(plan.split.input===from)plan.split.input=to
    plan.split.keys=Object.fromEntries(Object.entries(plan.split.keys||{}).map(([k,v])=>[k===from?to:k,v]))
  }
  for(const item of [...plan.steps,...plan.outputs,...(plan.bindings||[])]){
    if(item.input===from)item.input=to
    if(item.right===from)item.right=to
  }
}

// Only reconcile a variant spelling when exactly one real column matches.
function fieldSpelling(columns,name){
  if(!columns||!name||columns.includes(name)||!/[帐账]/.test(name))return name
  const matches=columns.filter(c=>c?.replaceAll('帐','账')===name.replaceAll('帐','账'))
  return matches.length===1?matches[0]:name
}

export function formatClarificationReply(questions,answers){
  return questions.flatMap(({id,question},i)=>{
    const {selected=[],custom=''}=answers[id]||{}
    const parts=[...selected,custom].map(value=>value.trim()).filter(Boolean)
    return parts.length?[(i+1)+'. '+question+'：'+parts.join('、')]:[]
  }).join('\n')
}

export function normalizeProposal(changes,plan,fields){
  if(changes.split&&plan){
    const next=applyProposal(plan,changes)
    const split=next.split
    const referenced=new Set([...next.outputs,...(next.bindings||[])].map(item=>item.input))
    const stages=new Set([...next.sources,...next.steps].map(s=>s.name))
    const stage=name=>stages.has(name)?name:next.outputs.find(o=>o.sheet===name)?.input||name
    split.input=stage(split.input)
    split.pattern=split.pattern||'{序号}_{分组}'
    const keys=new Map()
    for(const [name,field] of Object.entries(split.keys||{})){
      const input=stage(name)
      if(input===split.input||!referenced.has(input))continue
      if(keys.has(input)&&keys.get(input)!==field)throw Error('拆分字段冲突，请核对「'+input+'」')
      keys.set(input,field)
    }
    split.keys=Object.fromEntries(keys)
    changes={...changes,split}
  }
  if(!changes.steps?.length)return changes
  const columns=fields?projectedFields(plan,fields,changes):{}
  const steps=changes.steps.map(s=>{
    if(s.op==='unpivot')return {...s,keys:s.keys||[],match:s.match||[],fn:s.fn||'nonEmpty'}
    if(s.field)s={...s,field:fieldSpelling(columns[s.input],s.field)}
    if(s.op==='group'&&s.metrics)return {...s,metrics:s.metrics.map(c=>c.as==null&&c.field?{...c,as:c.field}:c)}
    if(s.op!=='join'||!s.keys?.length||!s.match?.length)return s
    // A repeated copy of the same single join key adds no condition.
    if(new Set(s.keys).size===1&&new Set(s.match).size===1)
      return {...s,keys:[s.keys[0]],match:[s.match[0]]}
    return s
  })
  return {...changes,steps}
}

// Mirror the local trial's dependency order. A new filter can feed an existing
// calculation without the model rewriting every intervening step.
function orderedSteps(steps,order){
  const byName=new Map(steps.map(s=>[s.name,s]))
  const done=new Set(),visiting=new Set()
  function visit(name){
    if(!byName.has(name)||done.has(name))return
    if(visiting.has(name))throw Error('加工步骤「'+name+'」循环引用，请调整来源')
    visiting.add(name)
    const s=byName.get(name)
    visit(s.input)
    if(['join','append','reconcile'].includes(s.op))visit(s.right)
    visiting.delete(name)
    done.add(name)
  }
  for(const name of order||byName.keys())visit(name)
  const names=[...done]
  if(names.length!==steps.length||order&&(order.length!==names.length||order.some((v,i)=>v!==names[i])))
    throw Error('请检查步骤名称和顺序，先生成要引用的列')
  return names.map(name=>byName.get(name))
}

export function hasEdits(patch){
  return !!(patch?.split||patch?.stepOrder?.length||Object.keys(patch?.remove||{}).length||
    [...Object.keys(sections),'bindings'].some(key=>patch?.[key]?.length))
}

// Rebase the latest verified revision onto the unmodified editor draft.
// Compute deletions from the final state, including cancelled earlier edits.
export function cumulativeProposal(base,previous,delta){
  const next=applyProposal(previous,delta)
  const remove={}
  const patch={...delta,replaceOutputs:false}
  delete patch.remove
  delete patch.stepOrder
  delete patch.split
  for(const key of [...Object.keys(sections),'bindings']){
    const id=v=>key==='bindings'?v.sheet+'!'+v.cell:key==='outputs'?v.sheet:v.name
    const ids=new Set((next[key]||[]).map(id))
    const missing=(base[key]||[]).filter(v=>!ids.has(id(v)))
    if(key!=='sources'&&missing.length)remove[key]=missing.map(v=>key==='bindings'?{sheet:v.sheet,cell:v.cell}:id(v))
    patch[key]=next[key]||[]
  }
  if(next.split)patch.split=next.split
  else if(base.split)remove.split=true
  if(Object.keys(remove).length)patch.remove=remove
  const {changed}=reviewChanges(base,patch)
  Object.assign(patch,changed)
  if(!changed.split)delete patch.split
  const order=next.steps.map(s=>s.name)
  const computed=applyProposal(base,patch)
  if(computed.steps.some((s,i)=>s.name!==order[i]))patch.stepOrder=order
  // Keep the full output order if the first suggestion replaced imported defaults.
  if(computed.outputs.some((o,i)=>o.sheet!==next.outputs[i].sheet)){
    patch.replaceOutputs=true
    patch.outputs=next.outputs
  }
  return patch
}

export function applyProposal(plan,changes){
  const next=clone(plan)
  if(changes.split){
    const rule=next.split?.serialRule||next.serialRule
    next.split=clone(changes.split)
    if(rule&&!next.split.serialRule)next.split.serialRule=rule
  }
  if(changes.replaceOutputs&&changes.outputs?.length)next.outputs=[]
  for(const section of Object.keys(sections)){
    const key=section==='outputs'?'sheet':'name'
    for(const item of changes[section]||[]){
      const index=next[section].findIndex(v=>v[key]===item[key])
      let value=clone(item)
      if(section==='sources')value={...source(item.name),...value}
      if(section==='outputs')value={...output(item.sheet,item.input),...value}
      if(section==='steps')value={...newStep(item.op,item.name,item.input,item.right),...value}
      if(index<0)next[section].push(value)
      else next[section][index]=value
    }
  }
  for(const binding of changes.bindings||[]){
    const list=next.bindings??=[]
    const i=list.findIndex(b=>b.sheet===binding.sheet&&b.cell===binding.cell)
    if(i<0)list.push(clone(binding))
    else list[i]=clone(binding)
  }
  const remove=changes.remove
  if(remove?.split){
    if(next.split?.serialRule)next.serialRule=next.split.serialRule
    delete next.split
  }
  if(remove?.steps)next.steps=next.steps.filter(s=>!remove.steps.includes(s.name))
  if(remove?.outputs)next.outputs=next.outputs.filter(o=>!remove.outputs.includes(o.sheet))
  if(remove?.bindings)next.bindings=(next.bindings||[]).filter(b=>!remove.bindings.some(r=>r.sheet===b.sheet&&r.cell===b.cell))
  if(changes.steps?.length||changes.stepOrder)next.steps=orderedSteps(next.steps,changes.stepOrder)
  return next
}

export const modes={rows:'逐行展开',first:'首行值',sum:'合计',count:'行数',serial:'流水号'}

// Check proposed field names before the server runs the actual calculations.
export function projectedFields(plan,fields,proposal){
  const columns=Object.assign(Object.create(null),fields)
  for(const s of applyProposal(plan,proposal).steps){
    const left=columns[s.input]
    if(!left)continue
    let names=left
    if(['calc','if','formula','reconcile'].includes(s.op))names=[...left,s.as]
    if(s.op==='ledger')names=[...new Set([...left,'借方','贷方','滚动余额'])]
    if(s.op==='select'&&s.metrics?.length)names=s.metrics.map(c=>c.as||c.field)
    if(s.op==='pivot')names=fields[s.name]||[...(s.keys||[])]
    if(s.op==='unpivot')names=[...(s.keys||[]),s.field?.trim()||'项目',s.as?.trim()||'数值']
    if(s.op==='group')names=[...(s.keys||[]),...(s.metrics||[]).map(c=>c.as)]
    if(s.op==='join'&&columns[s.right]){
      const extra=columns[s.right].filter(f=>!s.match?.includes(f))
      names=[...left,...extra.map(f=>left.includes(f)?s.right+'.'+f:f)]
    }
    columns[s.name]=names
  }
  return columns
}

export function suggestionProblem(book,b,columns,marks,automatic){
  const reason=bindingProblem(book,b,true)
  if(reason)return reason
  if(!columns[b.input]?.includes(b.field))return '取值表中没有这个字段，请先指定来源或计算步骤'
  if(automatic&&b.mode==='rows'&&marks.some(v=>v.sheet===b.sheet&&v.cell!==b.cell&&v.mode==='rows'&&rowNumber(v)===rowNumber(b)&&
    v.input===b.input&&v.field===b.field&&!bindingProblem(book,v,true)))
    return '同一个字段被分配到多个明细列，请说明各列的取值规则'
  return ''
}

// An output is a projection of a stage. Resolve it to the actual field before
// showing the suggestion. Only calc/if/formula preserve both row order and all inputs.
export function resolveBindingSources(plan,fields,proposal,automaticLayout=[]){
  if(!proposal?.bindings?.length)return proposal
  const next=applyProposal(plan,proposal)
  const marks=proposal.bindings.map(b=>{
    if(Object.hasOwn(fields,b.input))return {...b,field:fieldSpelling(fields[b.input],b.field)}
    const out=next.outputs.find(o=>o.sheet===b.input)
    if(!out)return {...b}
    const col=out.columns?.find(c=>c.as===b.field)
    return {...b,input:out.input,field:col?.field||b.field}
  })
  for(const rows of detailBands(marks)){
    if(new Set(rows.map(b=>b.input)).size<2)continue
    for(const candidate of rows){
      const upstream=new Set([candidate.input])
      let step=next.steps.find(s=>s.name===candidate.input)
      while(step&&['calc','if','formula'].includes(step.op)&&!upstream.has(step.input)){
        upstream.add(step.input)
        step=next.steps.find(s=>s.name===step.input)
      }
      if(rows.every(b=>upstream.has(b.input))){
        for(const b of rows)b.input=candidate.input
        break
      }
    }
  }
  // Legacy automatic suggestions may copy columns by ordinal position.
  // Only align a complete row with an unambiguous one-to-one header match.
  const adjustments=[]
  for(const group of detailBands(marks)){
    if(!automaticLayout.length||group.length<2||new Set(group.map(b=>b.input)).size!==1)continue
    const titles=automaticLayout.find(s=>s.sheet===group[0].sheet)?.detailTargets
    const columns=fields[group[0].input]
    if(!titles||!columns)continue
    const names=group.map(b=>titles[b.cell])
    if(new Set(names).size!==group.length||!names.every(n=>n&&columns.includes(n)))continue
    if(Object.keys(titles).filter(at=>rowNumber({cell:at})===rowNumber(group[0])).length!==group.length)continue
    if(group.every((b,i)=>b.field===names[i]))continue
    group.forEach((b,i)=>{b.field=names[i]})
    adjustments.push(group[0].sheet+' 第 '+rowNumber(group[0])+' 行已按同名表头对齐，请核对。')
  }
  return {...proposal,bindings:marks,...(adjustments.length?{reviewNotes:[...(proposal.reviewNotes||[]),...adjustments]}:{})}
}

const placeholder=value=>/^(?:\{\{[^{}]{1,80}\}\}|\$\{[^{}]{1,80}\})$/.test(value)||
  /^x{2,}/i.test(value)&&!/(合计|小计|汇总|总计)/.test(value)
const rowNumber=b=>Number(b.cell.match(/\d+$/)[0])
export function detailBands(marks){
  const bands=new Map()
  for(const b of marks){
    if(b.mode!=='rows')continue
    const key=JSON.stringify([b.sheet,rowNumber(b)])
    if(!bands.has(key))bands.set(key,[])
    bands.get(key).push(b)
  }
  return [...bands.values()].sort((a,b)=>rowNumber(a[0])-rowNumber(b[0]))
}

export function layoutHints(book){
  if(!book)return []
  return book.sheets.map(s=>{
    const labels={},formulas=[],merges=[],fixedCells=[],detailTargets={},valueTargets={}
    const formulaRows=new Set()
    for(let j=0;j<s.lines.length;j++)for(const c of s.lines[j].cells){
      const text=c.text.trim().replace(/\d{4}[.\/-]\d{1,2}[.\/-]\d{1,2}/g,'…')
      if(c.across>1||c.down>1)merges.push([c.address,c.across,c.down])
      if(text.startsWith('=')){formulas.push(c.address);formulaRows.add(j)}
      else if(text && text.length<=24 && !/[0-9]{4,}|@|(?<![贵本])公司|联系人|电话|地址|邮编/.test(text) && !/^[-+.,…0-9% ]+$/.test(text)
        && Object.keys(labels).length<65)labels[c.address]=text
      // Redacted text still occupies a cell. Disclose the protected coordinate only.
      else if(text&&!placeholder(text)&&fixedCells.length<80)fixedCells.push(c.address)
    }
    const colHeader=new Map()
    for(let j=0;j<s.lines.length;j++){
      const rowLabels=s.lines[j].cells.map(c=>[c,labels[c.address]]).filter(([,v])=>v)
      const headerCandidates=rowLabels.filter(([c,label])=>!/[:：]/.test(label)&&c.down===1)
      if(j<s.lines.length-1){
        const next=s.lines[j+1].cells
        if(!next.some(c=>c.across>1||c.down>1)){
          const targets=[]
          for(const [c,label] of headerCandidates){
            if(c.across>1)continue
            const dest=c.address.replace(/\d+$/,String(j+2))
            if(next.some(d=>d.address===dest&&!d.text.trim()))targets.push([dest,label])
          }
          if(targets.length>=2){
            for(const [dest,label] of targets)if(Object.keys(detailTargets).length<30)detailTargets[dest]=label
          }
        }
      }
      if(headerCandidates.length>=2){
        for(const [c,label] of headerCandidates)colHeader.set(c.address.replace(/\d+$/,''),label)
      }
      if(formulaRows.has(j))continue
      const leftTexts=[]
      for(const c of s.lines[j].cells){
        const label=labels[c.address],t=c.text.trim()
        if(label){if(label.length<=10)leftTexts.push(label);continue}
        if(!leftTexts.length||(t&&!placeholder(t))||detailTargets[c.address]||Object.keys(valueTargets).length>=30)continue
        const header=colHeader.get(c.address.replace(/\d+$/,''))
        const parts=[...leftTexts.slice(-2),...(header&&!leftTexts.includes(header)?[header]:[])]
        valueTargets[c.address]=parts.join(' / ')
      }
    }
    return {sheet:s.name,rows:s.lines.length,columns:s.widths.length,labels,fixedCells,formulas:formulas.slice(0,60),merges:merges.slice(0,40),detailTargets,valueTargets}
  })
}

// Give the model the actual destination coordinates, not just the labels above them.
export function layoutPrompt(book){
  const hints=layoutHints(book)
  const lines=['按 layout 逐表判断哪些位置需要填入数据，保留已有公式和固定内容。返回 bindings，只填写实际存在的区域，不新增模板中没有的明细或合计。能唯一确定时直接试算，影响结果的歧义集中一次确认。']
  for(const [i,s] of book.sheets.entries()){
    const labels=hints[i].labels
    const values=Object.entries(hints[i].valueTargets)
    if(values.length)lines.push(s.name+'：单值候选 '+values.map(([k,v])=>k+'('+v+')').join('、')+'。')
    const placeholders=Object.entries(labels).filter(([,v])=>placeholder(v))
    if(placeholders.length)lines.push(s.name+'：首行值 first '+placeholders.map(([k,v])=>k+'('+v+')').join('、')+'。')
    const targets=Object.entries(hints[i].detailTargets)
    if(targets.length)lines.push(s.name+'：明细 '+targets.map(([k,v])=>k+'('+v+')').join('、')+'。')
  }
  return lines.join('\n').slice(0,1500)
}
export function bindingProblem(book,b,automatic=false){
  const sh=book?.sheets.find(s=>s.name===b.sheet)
  const target=sh?.lines.flatMap(r=>r.cells).find(c=>c.address===b.cell)
  if(!target)return '位置不在可标注范围内'
  const value=target.text.trim()
  const row=Number(b.cell.match(/\d+/)[0])-1
  if(value.startsWith('=')&&(automatic||!b.replaceFormula))return '此处已有公式，请选择空白格'
  if(automatic&&value&&!placeholder(value))return '此处已有内容，如需替换请手动标注'
  if(automatic&&b.mode==='sum'){
    const column=b.cell.match(/^[A-Z]+/)[0]
    const before=sh.lines[row-1]
    // Adjacent sections may each have their own subtotal immediately below the input.
    const next=sh.lines[row+1]?.cells.find(c=>c.address===column+(row+2))
    const ownSubtotal=next?.text.replaceAll('$','').toUpperCase()==='=SUM('+b.cell+':'+b.cell+')'
    if(!ownSubtotal&&before?.cells.some(c=>c.address===column+row&&c.text.startsWith('=SUM(')))
      return '上一行已有合计公式'
  }
  if(b.mode==='rows'){
    const merged=sh.lines.some((line,i)=>i<=row&&line.cells.some(c=>
      (c.across>1||c.down>1)&&i+c.down>row))
    if(merged)return '明细样板行不能包含合并区域'
  }
  return ''
}
export function description(s){
  if(s.sheet!==undefined && !s.op)return s.input?'输出 '+s.input+' · '+(s.columns?.map(c=>c.as||c.field).join('、')||'全部列'):(s.sheet||'第一张表')+' · 第 '+s.header+' 行表头'
  const fn=functions[s.fn]||''
  if(s.op==='formula')return s.input+' 用 '+s.arg+' 计算「'+s.as+'」'
  if(s.op==='ffill')return s.input+' 向下填充空白：'+(s.keys||[]).join('、')+(s.field?'，按「'+s.field+'」变化重置':'')
  if(s.op==='pivot')return s.input+' 按 '+(s.keys||[]).join('、')+' 交叉透视「'+s.field+'」，'+(s.fn==='count'?'按行计数':s.arg+fn)+(s.as?'，列名前缀 '+s.as:'')
  if(s.op==='unpivot')return s.input+' 逆透视 '+(s.match||[]).join('、')+' → '+(s.field||'项目')+'、'+(s.as||'数值')+'，'+(fn||functions.nonEmpty)
  if(s.op==='subtotal')return s.input+' 按 '+s.keys?.join(' → ')+' 逐层小计 '+s.match?.join('、')
  if(s.op==='reconcile')return s.input+' 清理零净额重分类、清账、空摘要凭证组、反记账对与提前开票税金调整，按 '+s.keys.slice(0,2).join('、')+' 匹配 '+s.right+' 的 '+s.match.slice(0,2).join('、')+'，将 '+s.match[2]+' 写入 '+s.as+(s.fn==='fallback'?'。整组无匹配时取该客户全部有效流水，可能跨组重复':'。仅保留匹配的流水')
  if(s.op==='ledger'&&s.fn==='columns')return s.input+' 按 '+(s.keys||[]).join('、')+' 逐笔累计借方「'+s.field+'」减贷方「'+(s.match?.[0]||'')+'」，保留红冲并分组小计'
  if(s.op==='ledger')return s.input+' 按 '+(s.keys||[]).join('、')+' 逐笔累计「'+s.field+'」，正数记借方、负数记贷方，每组末尾加小计'
  if(s.op==='dedup')return s.input+' 按 '+(s.keys||[]).join('、')+' 去重，'+(s.fn==='first'?'保留首行':fn)
  if(s.op==='group')return s.input+' 按 '+(s.keys?.join('、')||'全表')+' 汇总 '+s.metrics?.map(c=>(c.field||'行')+functions[c.fn]+' → '+c.as).join('，')
  if(s.op==='join')return s.input+' 与 '+s.right+' 按 '+s.keys?.join('、')+' = '+s.match?.join('、')+' '+(fn||'一对一')+'关联'
  if(s.op==='append')return s.input+' + '+s.right
  if(s.op==='select')return s.input+' · '+s.metrics?.map(c=>c.field+' → '+(c.as||c.field)).join('，')
  return [s.input,s.field,fn,s.constant?'“'+(s.arg??'')+'”':s.arg,s.op==='if'?s.yes+' / '+s.no:'',s.as?'→ '+s.as:''].filter(Boolean).join(' ')
}

// Compare normalized values for display only. The server still verifies the full proposed configuration.
function canonical(value){
  if(Array.isArray(value))return value.map(canonical)
  if(!value||typeof value!=='object')return value
  const entries=Object.entries(value).filter(([,v])=>v!=null).sort(([a],[b])=>a.localeCompare(b))
  return Object.fromEntries(entries.map(([k,v])=>[k,canonical(v)]))
}
export function reviewChanges(plan,patch){
  const same=(a,b)=>JSON.stringify(canonical(a))===JSON.stringify(canonical(b))
  const kept=[],changed={}
  for(const key of [...Object.keys(sections),'bindings']){
    const id=v=>key==='outputs'?v.sheet:key==='bindings'?v.sheet+'!'+v.cell:v.name
    const previous=new Map((plan[key]||[]).map(v=>[id(v),v]))
    const normalize=v=>key==='steps'?{...newStep(v.op,v.name,v.input,v.right),...v}:v
    changed[key]=(patch[key]||[]).filter(v=>{
      const old=previous.get(id(v))
      if(!old||!same(normalize(old),normalize(v)))return true
      kept.push(id(v));return false
    })
  }
  if(patch.split){
    if(same(plan.split,patch.split))kept.push('文件分组与命名')
    else changed.split=patch.split
  }
  const removed=plan.outputs.filter(o=>patch.remove?.outputs?.includes(o.sheet)||patch.replaceOutputs&&!patch.outputs.some(v=>v.sheet===o.sheet))
  return {changed,kept,removed}
}

export const emptyOverrides=()=>({sources:{},cleanNumbers:false})

export function excludeGroups(current,keys){
  return {...current,excludeGroups:[...new Set([...(current.excludeGroups||[]),...keys])]}
}

export function mergeFixes(current,fixes){
  const next=clone(current)
  const sources=new Map(Object.entries(next.sources))
  for(const fix of fixes){
    if(fix.kind==='NORMALIZE_KEYS'){next.normalizeKeys=true;continue}
    if(fix.kind==='CLEAN_NUMBERS'){next.cleanNumbers=true;continue}
    if(!['HEADER','ALIAS'].includes(fix.kind))continue
    const source=sources.get(fix.source)||{aliases:{}}
    if(fix.kind==='HEADER')source.header=fix.header
    else source.aliases={...source.aliases,[fix.actualField]:fix.targetField}
    sources.set(fix.source,source)
  }
  return {...next,sources:Object.fromEntries(sources)}
}

export function runtimeRules(overrides){
  const sources=Object.entries(overrides.sources)
  const list=sources.flatMap(([name,{header,aliases}])=>[
    ...(header?['表头第 '+header+' 行']:[]),
    ...Object.entries(aliases).map(([from,to])=>from+'→'+to)
  ].map(rule=>sources.length>1?name+' · '+rule:rule))
  if(overrides.cleanNumbers)list.push('数值格式清理')
  if(overrides.normalizeKeys)list.push('忽略拆分键前导零与空格')
  if(overrides.excludeGroups?.length)list.push('已排除 '+overrides.excludeGroups.length+' 个分组')
  return list.join(' · ')
}

const categoryNames={FILTERED_OUT:'步骤筛除',ABSENT_IN_SOURCE:'原表缺失',KEY_FORMAT:'格式差异',RECONCILE_DIFF:'金额差额'}
export function evidenceSummary(items=[]){
  const counts=new Map()
  for(const {category} of items)counts.set(category,(counts.get(category)||0)+1)
  return Object.entries(categoryNames).filter(([key])=>counts.has(key))
    .map(([key,label])=>label+' '+counts.get(key))
}

export function nextRepair(history,error,outdated,closed){
  if(!error||outdated||closed||history.length>=2)return null
  return {attempt:history.length+1,error:String(error).slice(0,512)}
}
export function emptyFilterError(plan,stages){
  if(!plan?.steps?.length||!stages?.length)return ''
  const counts=new Map(stages.map(s=>[s.name,s.count]))
  const fed=new Set()
  for(const step of plan.steps){
    if(step.input)fed.add(step.input)
    if(step.right)fed.add(step.right)
  }
  for(const b of plan.bindings||[])if(b.mode==='rows'&&b.input)fed.add(b.input)
  for(const s of plan.steps){
    if(s.op!=='filter'||!s.constant||!['eq','ne','in','notIn','contains'].includes(s.fn))continue
    const up=counts.get(s.input),now=counts.get(s.name)
    if(up>0&&now===0&&fed.has(s.name))
      return `步骤「${s.name}」将上游 ${up} 行全部筛为 0 行，请核对「${s.field}」筛选值是否与原表真实编码一致，或移除无根据的编码筛选`
  }
  return ''
}
export const healSummary=(history,failed=false)=>failed?'已尝试自动修复 '+history.length+' 次':'已自动修复 '+history.length+' 处试跑问题'
export const chatMessages=history=>history.filter(m=>['assistant','user'].includes(m?.role)&&!m.repair&&typeof m.content==='string')
  .slice(-16).map(({id,role,content})=>({id,role,content:content.slice(0,2500)}))

export function readChat(key){
  try{
    const raw=sessionStorage.getItem(key)
    if(!raw||raw.length>64000)return null
    const {messages,understood,clarification,answers,answeredOnce,modelId,decisions}=JSON.parse(raw)
    if(!Array.isArray(messages)||!Array.isArray(understood)||!answers||typeof answers!=='object')return null
    // A cached question card from a legacy local shortcut cannot stand in for a model response.
    if(clarification?.standard||clarification?.localDesign)return null
    if(clarification&&(!Array.isArray(clarification.questions)||clarification.questions.some(q=>
      !Array.isArray(answers[q.id]?.selected)||typeof answers[q.id]?.custom!=='string')))return null
    const history=chatMessages(messages),turns=retainedDecisions(decisions,history)
    return {messages:history,understood:understood.filter(v=>typeof v==='string').slice(0,20),clarification,answers,
      ...(turns.length?{decisions:turns}:{}),
      ...(Number.isSafeInteger(modelId)&&modelId>0?{modelId}:{}),...(answeredOnce===true?{answeredOnce:true}:{})}
  }catch{return null}
}
export function saveChat(key,session){
  try{
    if(!session){sessionStorage.removeItem(key);return}
    const {messages,understood,clarification,answers}=session
    const data={messages:chatMessages(messages),understood:understood.slice(0,20),clarification,answers}
    if(session.answeredOnce)data.answeredOnce=true
    if(Number.isSafeInteger(session.modelId)&&session.modelId>0)data.modelId=session.modelId
    for(const answer of Object.values(answers))if(answer.custom.length>2500)return
    const turns=retainedDecisions(session.decisions,data.messages)
    if(turns.length)data.decisions=turns
    let text=JSON.stringify(data)
    // Expendable display metadata must never displace the conversation.
    while(text.length>64000&&data.decisions?.length){data.decisions.shift();text=JSON.stringify(data)}
    while(text.length>64000&&data.messages.length){data.messages.shift();text=JSON.stringify(data)}
    if(text.length<=64000)sessionStorage.setItem(key,text)
  }catch{ /* Storage can be unavailable in private windows. */ }
}
