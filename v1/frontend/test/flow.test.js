import test from 'node:test'
import assert from 'node:assert/strict'
import {formatClarificationReply,normalizeProposal,applyProposal,reviewChanges,examples,rename,clone,newStep,description,layoutHints,bindingProblem,
  layoutPrompt,projectedFields,suggestionProblem,resolveBindingSources,emptyFilterError} from '../src/flow.js'

test('automatic detail alignment requires a complete unique row of actual headers',()=>{
  const plan={sources:[],steps:[],outputs:[]},fields={清单:['编号','科目','说明']}
  const proposal={bindings:['A4','B4'].map((cell,i)=>({sheet:'登记',cell,input:'清单',mode:'rows',field:fields.清单[i]}))}
  const map=detailTargets=>resolveBindingSources(plan,fields,proposal,[{sheet:'登记',detailTargets}])
  const aligned=map({A4:'科目',B4:'说明'})
  assert.deepEqual(aligned.bindings.map(b=>b.field),['科目','说明'])
  assert.match(aligned.reviewNotes[0],/同名表头/)
  for(const titles of [{A4:'科目',B4:'缺列'},{A4:'科目',B4:'科目'},{A4:'科目',B4:'说明',C4:'编号'}])
    assert.deepEqual(map(titles).bindings,proposal.bindings)
  assert.deepEqual(resolveBindingSources(plan,fields,proposal).bindings,proposal.bindings)
})

test('clarification replies combine options and notes in question order and omit unanswered items',()=>{
  const questions=[{id:'a',question:'拆分字段'},{id:'b',question:'文件命名'},{id:'c',question:'保留科目'},{id:'d',question:'备注'}]
  const answers={c:{selected:['应收','预收'],custom:'  排除重分类  '},a:{selected:['SAP代码']},d:{custom:'  按日期升序 '}}
  assert.equal(formatClarificationReply(questions,answers),'1. 拆分字段：SAP代码\n3. 保留科目：应收、预收、排除重分类\n4. 备注：按日期升序')
  assert.deepEqual(answers.c.selected,['应收','预收'])
})
test('blank or missing clarification answers do not produce a message',()=>{
  assert.equal(formatClarificationReply([{id:'a'},{id:'b'}],{a:{selected:[],custom:'  '}}),'')
  assert.equal(formatClarificationReply([],{}),'')
})

test('agent changes are staged and preserve unrelated sheets and sources',()=>{
  const plan=examples.sales.plan
  const patch={steps:[{name:'未收',op:'filter',input:'计算未收款',field:'未收款',fn:'gt',constant:true,arg:'0'}],
    outputs:[{sheet:'客户回款表',input:'未收'}]}
  const next=applyProposal(plan,patch)
  assert.equal(next.steps.length,6)
  assert.equal(plan.steps.length,5)
  assert.equal(next.outputs[0].input,'未收')
  assert.equal(plan.outputs[0].input,'计算未收款')
  assert.deepEqual(next.outputs[1],plan.outputs[1])
  assert.match(description(next.steps.at(-1)),/未收款 大于/)
})
test('renaming a source updates all references',()=>{
  const plan=clone(examples.sales.plan)
  rename(plan,'订单','销售明细')
  rename(plan,'客户名册','客户资料')
  assert.equal(plan.outputs[1].input,'销售明细')
  assert.equal(plan.steps[0].input,'销售明细')
  assert.equal(plan.steps[3].right,'客户资料')
  assert.equal(newStep('if','分类','订单').yes,'是')
})
test('agent receives short layout hints and cannot replace fixed labels or formulas',()=>{
  const row=(...cells)=>({cells:cells.map(([address,text,across=1])=>({address,text,across,down:1}))})
  const book={sheets:[{name:'订货',widths:[100,100],lines:[
    row(['A1','商品',2]),row(['A2','电话 1234567'],['B2','1200']),
    row(['A3',''],['B3','=SUM(B1:B2)'])
  ]}]}
  const [h]=layoutHints(book)
  assert.deepEqual(h.labels,{A1:'商品'})
  assert.deepEqual(h.fixedCells,['A2','B2'])
  assert.doesNotMatch(JSON.stringify(h),/电话|1234567|1200/)
  assert.deepEqual(h.formulas,['B3'])
  assert.deepEqual(h.merges,[['A1',2,1]])
  assert.deepEqual(h.detailTargets,{})
  assert.deepEqual(h.valueTargets,{})
  const book2={sheets:[{name:'函',widths:[100,100],lines:[
    row(['A1','致：'],['B1','']),
    row(['A2','示例设备有限公司'],['B2','']),
    row(['A3','开票情况'],['B3','贵公司欠本公司']),
    row(['A4','已发货'],['B4','']),
    row(['A5','合计'],['B5','=SUM(B4:B4)'])
  ]},{name:'明细',widths:[100,100],lines:[
    row(['A1','合同号'],['B1','金额']),
    row(['A2',''],['B2','']),
    row(['A3','合计'],['B3',''])
  ]}]}
  const [h1,h2]=layoutHints(book2)
  assert.equal(h1.labels.A2,undefined)
  assert.equal(h1.labels.B3,'贵公司欠本公司')
  assert.deepEqual(h1.valueTargets,{B1:'致：',B4:'已发货 / 贵公司欠本公司'})
  assert.deepEqual(h2.detailTargets,{A2:'合同号',B2:'金额'})
  assert.deepEqual(h2.valueTargets,{B3:'合计 / 金额'})
  const problem=(cell,auto=true,mode='first')=>bindingProblem(book,{sheet:'订货',cell,mode},auto)
  assert.match(problem('A1'),/已有内容/)
  assert.equal(problem('A1',false),'')
  assert.match(problem('A1',false,'rows'),/合并/)
  assert.match(problem('B1'),/范围/)
  assert.match(problem('B3',false),/公式/)
  assert.equal(problem('A3'),'')
})
test('proposals merge by sheet and address and preserve undo state',()=>{
  const original={sheet:'清单',cell:'A2',input:'商品',field:'商品',mode:'rows'}
  const plan={...examples.stock.plan,bindings:[original,{...original,sheet:'明细'}]}
  const next=applyProposal(plan,{bindings:[{...original,input:'建议补货'},{...original,cell:'B2',field:'库存'}]})
  rename(next,'商品','库存表')
  assert.deepEqual(next.bindings.map(b=>b.input),['建议补货','库存表','库存表'])
  assert.deepEqual(plan.bindings.map(b=>b.input),['商品','商品'])
})
test('header candidates do not overwrite or complete the model response, and existing totals stay protected',()=>{
  const row=(i,a,b)=>({cells:[a,b].map((text,j)=>({address:'AB'[j]+i,text,across:1,down:1}))})
  const sheet='采购建议',input='建议补货'
  const book={sheets:[{name:sheet,widths:[90,90],lines:[row(1,'商品','补货数量'),row(2,'',''),row(3,'合计','=SUM(B2:B2)'),row(4,'','')]}]}
  const failed={sheet,input,field:'货号',cell:'A2',mode:'rows'}
  const proposal={bindings:[failed]}
  const result=resolveBindingSources(examples.stock.plan,{[input]:['货号','商品','补货数量']},proposal)
  assert.match(layoutPrompt(book),/明细 A2\(商品\)、B2\(补货数量\)/)
  assert.deepEqual(result.bindings,[failed])
  assert.equal(proposal.bindings[0].field,'货号')
  assert.match(bindingProblem(book,{sheet,mode:'sum',cell:'B4'},true),/已有合计/)
})
test('suggestions can bind to new step fields but ambiguous or missing columns are flagged',()=>{
  const row={cells:['A1','B1'].map(address=>({address,text:'',across:1,down:1}))}
  const book={sheets:[{name:'清单',lines:[row]}]}
  const columns=projectedFields(examples.stock.plan,{商品:['商品','库存','补货线']},{
    steps:[{name:'差额',input:'建议补货',op:'calc',fn:'sub',field:'补货数量',arg:'库存',as:'净差额'}]})
  const a={sheet:'清单',cell:'A1',input:'差额',field:'净差额',mode:'rows'}
  const both=[a,{...a,cell:'B1'}]
  assert.equal(suggestionProblem(book,a,columns,[a],true),'')
  assert.match(suggestionProblem(book,a,columns,both,true),/多个明细列/)
  assert.equal(suggestionProblem(book,a,columns,both,false),'')
  assert.match(suggestionProblem(book,{...a,field:'无此列'},columns,[a],true),/没有这个字段/)
})
test('resolve output aliases and align computed columns without merging different filtered sets',()=>{
  const plan=examples.stock.plan
  const fields=projectedFields(plan,{商品:['商品','库存','补货线']},{})
  const a={sheet:'采购建议',cell:'A3',input:'库存不足',field:'商品',mode:'rows'}
  const b={...a,cell:'D3',input:'采购建议',field:'补货数量'}
  const resolve=first=>resolveBindingSources(plan,fields,{bindings:[first,b]}).bindings.map(v=>v.input)
  assert.deepEqual(resolve(a),['建议补货','建议补货'])
  assert.deepEqual(resolve({...a,input:'商品'}),['商品','建议补货'])
  assert.equal(b.input,'采购建议')
})

test('master example uses two SAP inputs, three template sheets and filtered ledger totals',()=>{
  const {files,plan}=examples.master
  assert.deepEqual(files.flat(),[['masterImport','导入底稿'],['masterFbl5n','FBL5N客户明细账']])
  assert.deepEqual(plan.sources.map(s=>s.header),[2,1])
  assert.equal(plan.steps.length,9)
  assert.ok(plan.instructions.length<1300)
  assert.match(description(plan.steps[1]),/车间发货日期首个非空值/)
  assert.match(description(plan.steps[5]),/属于任一值.*1122010020,2204010020/)
  assert.match(description({...plan.steps[5],fn:'notIn'}),/不属于任一值/)
  assert.match(description({...newStep('dedup','去重','A'),keys:['编号']}),/保留首行/)
  assert.equal(plan.bindings.length,16)
  assert.deepEqual(plan.bindings.filter(b=>b.sheet==='设备报表').map(b=>b.cell),['A8','C8','D8','E8','F8','G8'])
  assert.deepEqual([...new Set(plan.bindings.map(b=>b.sheet))],['询证函','设备报表','往来明细'])
  assert.equal(plan.bindings.find(b=>b.cell==='E9').input,'剔除重分类')
  assert.equal(plan.split.keys['逐合同计算余额'],'客户')
  assert.equal(plan.split.field,'SAP代码')
})
test('formula, explicit cardinality and subtotal steps retain the expected columns',()=>{
  const plan={sources:[],outputs:[],steps:[]}
  const steps=[{...newStep('formula','F','A'),as:'金额',arg:'ROUND([成本],2)'},
    {...newStep('join','J','F','B'),fn:'oneToMany',keys:['货号'],match:['代码']},
    {...newStep('subtotal','S','J'),keys:['货号'],field:'摘要',match:['金额']}]
  const fields=projectedFields(plan,{A:['货号','成本'],B:['代码','摘要']},{steps})
  assert.deepEqual(fields.S,['货号','成本','金额','摘要'])
  assert.match(description(steps[1]),/一对多/)
  assert.match(description(steps[2]),/逐层小计/)
  assert.equal(newStep('join','J','A','B').fn,'oneToOne')
})

test('review highlights only changed rules and shows outputs that will disappear',()=>{
  const plan=examples.master.plan
  const patch=clone(plan)
  patch.steps[2].op='formula'
  patch.replaceOutputs=true
  patch.outputs.pop()
  const {changed,kept,removed}=reviewChanges(plan,patch)
  assert.deepEqual(changed.steps.map(v=>v.name),['计算未开票'])
  assert.equal(changed.bindings.length,0)
  assert.deepEqual(removed.map(o=>o.sheet),['合同流水'])
  assert.ok(kept.includes('往来明细!E9'))
})

test('proposal aliases resolve consistently for split keys and cell bindings',()=>{
  const plan={sources:[],steps:[],outputs:[]}
  const patch=clone(examples.master.plan)
  delete patch.steps[1].metrics[0].as
  patch.split.input='合同与开票'
  patch.split.keys={'合同流水':'客户','剔除重分类':'客户'}
  for(const b of patch.bindings)if(b.input==='逐合同计算余额')b.input='合同流水'
  const normalized=normalizeProposal(patch,plan)
  assert.deepEqual(normalized.split,examples.master.plan.split)
  assert.equal(normalized.steps[1].metrics[0].as,'合同金额')
  assert.deepEqual(resolveBindingSources(plan,{},normalized).bindings,examples.master.plan.bindings)
  patch.split.keys['逐合同计算余额']='另一个字段'
  assert.throws(()=>normalizeProposal(patch,plan),/冲突/)
})

test('assistant resolves only unique accounting spelling variants on the referenced input',()=>{
  const plan={sources:[],steps:[],outputs:[]}
  const proposal={steps:[{name:'筛选',input:'账',op:'filter',field:'总帐科目',fn:'in',arg:'1,2'}]}
  const resolve=names=>normalizeProposal(proposal,plan,{账:names}).steps[0].field
  assert.equal(resolve(['总账科目']),'总账科目')
  assert.equal(resolve(['总账科目','总帐科目']),'总帐科目')
  assert.equal(resolve(['总账金额']),'总帐科目')
  const mark={sheet:'明细',input:'账',cell:'A1',field:'总账金额',mode:'sum'}
  assert.equal(resolveBindingSources(plan,{账:['总帐金额']},{bindings:[mark]}).bindings[0].field,'总帐金额')
})

test('a second section may sum into an input covered by its own subtotal',()=>{
  const row=(address,text)=>({cells:[{address,text,across:1,down:1}]})
  const sheet='询证函'
  const book={sheets:[{name:sheet,lines:[row('F1',''),row('F2','=SUM(F1:F1)'),row('F3',''),row('F4','=SUM(F3:F3)')]}]}
  assert.equal(bindingProblem(book,{sheet,cell:'F3',mode:'sum'},true),'')
  assert.match(bindingProblem(book,{sheet,cell:'F4',mode:'sum'},true),/已有公式/)
})

test('layout prompt skips metadata and requires two clean headers above blank cells',()=>{
  const row=(i,columns={})=>({cells:Object.entries(columns).map(([col,text])=>({address:col+i,text,across:1,down:1}))})
  const lines=[
    row(1,{A:'合同号',B:'单位:元'}),row(2,{A:'',B:''}),
    row(3,{A:'合同号',B:'型号规格'}),row(4,{A:'',B:'已填'}),
    row(5,{A:'截止日期：',H:'单位：元'}),row(6,{A:'',H:''}),
    row(7,{A:'合同号',B:'型号规格',C:'合同总价'}),row(8,{A:'',B:'',C:''})
  ]
  const prompt=layoutPrompt({sheets:[{name:'设备报表',widths:Array(8).fill(90),lines}]})
  assert.deepEqual(prompt.split('\n').slice(1),['设备报表：明细 A8(合同号)、B8(型号规格)、C8(合同总价)。'])
  assert.doesNotMatch(prompt,/A6|H6/)
})

test('emptyFilterError catches zero-row pipeline wipeouts without flagging leaf branches',()=>{
  const plan={
    steps:[
      {name:'未发货合同',op:'filter',input:'合同汇总',field:'车间发货日期',fn:'empty',constant:true,arg:''},
      {name:'筛科目',op:'filter',input:'FBL5N',field:'总账科目',fn:'in',constant:true,arg:'1122010000'},
      {name:'排序',op:'sort',input:'筛科目',field:'凭证日期',fn:'asc'}
    ],
    bindings:[{sheet:'询证函',cell:'F12',input:'未发货合同',field:'应收账款余额',mode:'sum'}]
  }
  assert.match(emptyFilterError(plan,[{name:'合同汇总',count:10},{name:'未发货合同',count:0},{name:'FBL5N',count:1446},{name:'筛科目',count:0},{name:'排序',count:0}]),/筛科目.*1446.*全部筛为 0 行/)
  assert.equal(emptyFilterError(plan,[{name:'合同汇总',count:10},{name:'未发货合同',count:0},{name:'FBL5N',count:1446},{name:'筛科目',count:1446},{name:'排序',count:1446}]),'')
})

test('fill-down, pivot and unpivot describe and project their output columns',()=>{
  const fill=newStep('ffill','填充','来源')
  assert.deepEqual(fill.keys,[])
  fill.keys.push('部门')
  fill.field='公司'
  assert.match(description(fill),/向下填充.*部门.*公司/)
  const wide=newStep('pivot','矩阵','填充')
  assert.equal(wide.fn,'sum')
  Object.assign(wide,{keys:['部门'],field:'月',arg:'金额'})
  assert.match(description(wide),/部门.*交叉透视.*月.*金额求和/)
  const long=newStep('unpivot','明细','矩阵')
  assert.equal(long.fn,'nonEmpty')
  assert.deepEqual(long.match,[])
  Object.assign(long,{keys:['部门'],match:['一月','二月']})
  assert.match(description(long),/逆透视.*一月、二月.*跳过空白/)
  const plan={sources:[],steps:[fill,wide,long],outputs:[]},fields={来源:['公司','部门','月','金额']}
  const projected=projectedFields(plan,fields,{})
  assert.deepEqual(projected.填充,fields.来源)
  assert.deepEqual(projected.矩阵,['部门'])
  assert.deepEqual(projected.明细,['部门','项目','数值'])
  fields.矩阵=['部门','一月','二月']
  Object.assign(long,{field:'月份',as:'金额',fn:'all'})
  assert.match(description(long),/保留空白/)
  const known=projectedFields(plan,fields,{})
  assert.deepEqual(known.矩阵,fields.矩阵)
  assert.deepEqual(known.明细,['部门','月份','金额'])
})
