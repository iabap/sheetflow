import test from 'node:test'
import assert from 'node:assert/strict'
import {reactive} from 'vue'
import {pendingReview,applyReview,excelSkillReport,retryAction,answerSupplement,composerEnter,answered,answerRules,decisionTurn,combineRules,genericDesignGoal,canRecommend,remainingQuestions,instructionText,explicitOutputs,explicitCells,namedCells} from '../src/designConversation.js'
import {bindingProblem,saveChat,readChat} from '../src/flow.js'

const questions=[
  {id:'q1',question:'按哪张表？',options:['日报','月报'],recommended:false},
  {id:'q2',question:'如何分组？',options:['按部门','不分组']}
]
const answers={q1:{selected:['月报'],custom:''},q2:{selected:[],custom:'按门店'}}

test('Excel review only reports executed skills and preserves their evidence and severity',()=>{
  const done={name:'核对明细',summary:'共 3 行',status:'done',details:['出库 3 行','目录 2 行']}
  const review={name:'核对表头',status:'review',summary:'需要确认',details:[' A1 ',null,'']}
  const error={name:'检查加工步骤',status:'error',summary:'第 3 步没有对应列'}
  const report=excelSkillReport([done,review,error])
  assert.equal(report.status,'error')
  assert.equal(report.summary,'3 项 · 1 项异常 · 1 项待核对')
  assert.deepEqual(report.items[0],{...done,label:'已执行'})
  assert.deepEqual(report.items[1].details,['A1'])
  assert.deepEqual(report.items[2].details,[])
  assert.equal(excelSkillReport([done,review]).status,'review')
  assert.doesNotMatch(JSON.stringify(excelSkillReport([done])),/通过/)
  for(const invalid of [null,{},[],[null,{status:'done'},{...done,status:'unknown'},{...done,status:'__proto__'}]]){
    assert.equal(excelSkillReport(invalid),null)
  }
})

test('retry uses current answers or the unchanged original intent, never overwriting a new draft',()=>{
  const automatic={automatic:true,typed:''}
  const manual={automatic:false,typed:'只填清单'}
  assert.equal(retryAction(null,'',{}),'')
  assert.equal(retryAction(automatic,''),'automatic')
  assert.equal(retryAction(automatic,'新的要求'),'')
  assert.equal(retryAction(manual,''),'manual')
  assert.equal(retryAction(manual,'只填清单'),'')
  assert.equal(retryAction(manual,'新的要求'),'')
  assert.equal(retryAction(manual,'',{questions}),'answers')
  assert.equal(retryAction(manual,'补充说明',{questions}),'')
})

test('Enter dispatches the composer except for newlines and IME selection',()=>{
  for(const extra of [{},{ctrlKey:true},{metaKey:true}])
    assert.equal(composerEnter({key:'Enter',...extra}),true)
  for(const extra of [{key:'a'},{shiftKey:true},{isComposing:true},{target:{composing:true}},{keyCode:229},{altKey:true}])
    assert.equal(composerEnter({key:'Enter',...extra}),false)
})

test('a retry keeps one supplement, a follow-up appends once, and editing replaces it',()=>{
  const first=answerSupplement({},' 只保留有效记录 ')
  assert.deepEqual(first,{supplement:'只保留有效记录'})
  assert.deepEqual(answerSupplement(first,''),first)
  const next=answerSupplement(first,'按门店拆分')
  assert.deepEqual(next,{supplement:'只保留有效记录\n按门店拆分',latestSupplement:'按门店拆分'})
  for(const typed of ['',next.latestSupplement,next.supplement])
    assert.deepEqual(answerSupplement(next,typed),next)
  assert.deepEqual(answerSupplement(next,'不拆分',true),{supplement:'不拆分'})
  assert.deepEqual(answerSupplement(next,'',true),{supplement:''})
  assert.deepEqual(answerSupplement({},'单独填写'),{supplement:'单独填写'})
})

test('Vue can watch and serialize clarification directives by label or address, including special sheet names',()=>{
  for(const sheet of ['清单','__proto__']){
    const layout=[{sheet,valueTargets:{A1:'部门'}}]
    const book={sheets:[{name:sheet,lines:[{cells:[{address:'A1'}]}]}]}
    for(const directives of [namedCells(layout,'只填部门'),explicitCells(book,'A1 填部门')]){
      const card=reactive({directives})
      assert.deepEqual(Object.entries(card.directives),[[sheet,{A1:'fill'}]])
      assert.deepEqual(JSON.parse(JSON.stringify(card)),{directives:{[sheet]:{A1:'fill'}}})
    }
  }
})

test('selected answers stay separate from question text, unpicked alternatives and free text',()=>{
  const choice=decisionTurn(questions,answers,'  排除已取消的记录  ')
  assert.deepEqual(choice,{items:[{question:'按哪张表？',answer:'月报'},{question:'如何分组？',answer:'按门店'}],supplement:'排除已取消的记录'})
  assert.doesNotMatch(JSON.stringify(choice),/日报|按部门|不分组/)
  assert.deepEqual(decisionTurn(questions,{},'').items,[])
})
test('only an unambiguous closed list of actual template labels can lock cells',()=>{
  const sheet={sheet:'记录',detailTargets:{A4:'日期',B4:'车间',C4:'工时',D4:'其他'},
    valueTargets:{C5:'合计 / 工时',D5:'合计 / 其他'}}
  const layout=[{sheet:'封面',valueTargets:{C1:'日期'}},sheet]
  const expected={记录:{A4:'fill',B4:'keep',C4:'fill',D4:'keep',C5:'fill',D5:'keep'}}
  assert.deepEqual(namedCells(layout,'保留明细。记录只填日期、工时和工时合计，其余列留空。'),expected)
  assert.deepEqual(namedCells([sheet],'仅填写“日期”、“工时”及“工时合计”'),expected)
  assert.deepEqual(namedCells(layout,'封面只填日期',expected),{...expected,封面:{C1:'fill'}})
  assert.deepEqual(namedCells(layout,'记录车间和未知列留空'),{记录:{B4:'keep'}})
  assert.deepEqual(namedCells(layout,'记录车间和日期不填'),{记录:{A4:'keep',B4:'keep'}})
  assert.deepEqual(namedCells(layout,'记录中哪些日期可以留空'),{})
  assert.equal(expected.封面,undefined)
  for(const text of ['只填日期','记录尽量填入工时','记录只填日期和时间','记录只填日期，工时另算','记录只填写工时等','记录不要只填日期'])
    assert.deepEqual(namedCells(layout,text),{},text)
  const ambiguous={...sheet,detailTargets:{...sheet.detailTargets,E4:'日期'}}
  assert.deepEqual(namedCells([ambiguous],'记录只填日期和车间'),{})
})

test('full layout detection does not swallow specific business instructions',()=>{
  for(const text of ['请按模板填充','帮我自动匹配一下','按这个模板生成方案'])assert.ok(genericDesignGoal(text),text)
  for(const text of ['只填第二张表','自动匹配并按日期排序','不要合计','请按模板填写，只保留在职员工','每个客户一份'])assert.ok(!genericDesignGoal(text),text)
})
test('answers are retained once and a repeated wording does not depend on question IDs',()=>{
  const rules=answerRules(questions,answers)
  assert.deepEqual(rules,['按哪张表？ 月报','如何分组？ 按门店'])
  assert.deepEqual(remainingQuestions([{id:'other',question:'按哪张表 ?'},questions[1]],rules),[])
  assert.deepEqual(remainingQuestions([...questions,...questions],rules.slice(0,1)),[questions[1]])
  assert.deepEqual(combineRules(['由用户审核',rules[0]],rules),['由用户审核',...rules])
  assert.equal(answered({selected:[],custom:' '}),false)
  assert.equal(answered(answers.q2),true)
})
test('a recommendation requires explicit model evidence, not just an option in first position',()=>{
  assert.equal(canRecommend(questions[0]),false)
  assert.equal(canRecommend(questions[1]),false)
  assert.equal(canRecommend({...questions[1],recommended:'true'}),false)
  assert.equal(canRecommend({...questions[1],recommended:true}),false)
  assert.equal(canRecommend({...questions[1],recommended:true,reason:'   '}),false)
  assert.equal(canRecommend({...questions[1],recommended:true,reason:'抬头只有部门列'}),false)
  const q={...questions[1],recommended:true,recommendedOption:'不分组',reason:'所有记录的部门一致'}
  assert.equal(canRecommend(q),true)
  assert.equal(canRecommend({...q,reason:' '}),false)
  assert.equal(canRecommend({...q,recommendedOption:'按月份'}),false)
  assert.equal(canRecommend({...q,options:['不分组','不分组']}),false)
  assert.equal(canRecommend({recommended:true,options:[]}),false)
})
test('a question and unselected alternatives do not become user instructions',()=>{
  const card={questions:[{id:'x',question:'日报 A3 填库存吗？',options:['日报 A3 填库存','日报 B3 取库存']}]}
  const answer={x:{selected:['日报 B3 取库存'],custom:'日报 C3 留空'}}
  assert.equal(instructionText(card,answer,' 日报 D1 填仓库 '),'日报 B3 取库存\n日报 C3 留空\n日报 D1 填仓库')
  assert.equal(instructionText(null,{},'单独汇总'),'单独汇总')
})
test('a closed output list applies only to explicitly named result sheets',async()=>{
  const {masterGoal}=await import('../src/flow.js')
  assert.deepEqual(explicitOutputs(masterGoal),['合同与开票','合同流水'])
  assert.deepEqual(explicitOutputs('请仅输出工作表「发运」、“退货”和"运费"。'),['发运','退货','运费'])
  assert.deepEqual(explicitOutputs('只输出“当日库存”，按数量排序。',['上月']),['当日库存'])
  for(const text of ['只输出“编号”和“数量”两列','只输出“仓库”及其他结果','不要只输出“仓库”','只输出明细'])assert.equal(explicitOutputs(text),undefined)
})
test('only whole template placeholders can be replaced, formulas and fixed text remain protected',()=>{
  const check=text=>bindingProblem({sheets:[{name:'表',lines:[{cells:[{text,address:'A1',across:1,down:1}]}]}]},
    {sheet:'表',cell:'A1',mode:'first'},true)
  assert.equal(check('{{负责人}}'),'')
  assert.equal(check('${仓库}'),'')
  assert.match(check('负责人 {{负责人}}'),/已有内容/)
  assert.match(check('=SUM(A2:A5)'),/公式/)
})

test('explicit coordinates survive clarification, without promoting ranges or adjacent codes',async()=>{
  const {explicitCells}=await import('../src/designConversation.js')
  const {masterGoal}=await import('../src/flow.js')
  const book={sheets:['询证函','设备报表','往来明细'].map(name=>({name,lines:Array.from({length:16},(_,i)=>({
    cells:[...'ABCDEFGH'].map(col=>({address:col+(i+1)}))
  }))}))}
  const rules=explicitCells(book,masterGoal)
  assert.equal(rules.询证函.F2,'fill')
  assert.equal(rules.询证函.F10,'fill')
  assert.equal(rules.设备报表.B8,'keep')
  assert.equal(rules.设备报表.G8,'fill')
  assert.equal(rules.往来明细.E9,'fill')
  assert.equal(Object.values(rules).flatMap(r=>Object.values(r)).filter(v=>v==='fill').length,16)
  const next=explicitCells(book,'设备报表!B8 改为填写规格。',rules)
  assert.equal(next.设备报表.B8,'fill')
  assert.equal(next.询证函.F2,'fill')
  assert.equal(rules.设备报表.B8,'keep')
  assert.deepEqual(explicitCells(book,'设备报表只读取 A2，参考 B1:B3，公式 =SUM(C2:C6)。'),{})
  assert.deepEqual(explicitCells(book,'A8 填数量'),{})
  assert.deepEqual(explicitCells(book,'询证函!$F$2 填编号，设备报表!A8 取明细'),{询证函:{F2:'fill'},设备报表:{A8:'fill'}})
})

test('the Excel check also hides old diagnostic instructions',()=>{
  const report=excelSkillReport([{name:'交付校验',status:'error',summary:'分文件 · SPLIT_EMPTY: 拆分字段存在空值',details:['请核对 split.input']}])
  assert.match(report.items[0].summary,/分组列为空/)
  assert.doesNotMatch(JSON.stringify(report),/SPLIT_|split\./)
})

test('missing recommendation refresh keeps stable indexes and never replaces a user answer or a different card',()=>{
  const questions=['甲','乙','丙','丁','戊'].map((question,i)=>({id:'q'+i,question,options:['统计','逐行'],multi:false}))
  Object.assign(questions[0],{recommended:true,recommendedOption:'统计',reason:'目标是总数'})
  questions[1].localEvidence=true
  questions[2].manualOnly=true
  const answers=Object.fromEntries(questions.map(q=>[q.id,{selected:[],custom:''}]))
  const pending=pendingReview(questions,answers)
  assert.deepEqual(pending.map(q=>q?.id??null),[null,null,null,'q3','q4'])
  const response=pending.map(q=>q&&({...q,recommended:true,recommendedOption:'逐行',reason:'目标包含明细',recommendationSource:'comparison'}))
  answers.q3.custom='我正在填写'
  response[4].question='已换模板'
  assert.equal(applyReview(questions,answers,response),0)
  response[4].question='戊'
  response[4].options=['统计','其他','逐行']
  assert.equal(applyReview(questions,answers,response),0)
  response[4].options=['统计','逐行']
  assert.equal(applyReview(questions,answers,response,'本机模型'),1)
  assert.equal(questions[4].reviewedBy,'本机模型')
  assert.equal(questions[3].recommended,undefined)
  assert.equal(questions[0].recommendedOption,'统计')
})

test('mid-flight rounds accept new questions with reused IDs and suppress answered questions',()=>{
  const column={id:'q_progress_1',question:'「S1」找不到列「客户」，使用哪一列？'}
  const split={id:column.id,question:'分文件需要把「S2」对应到「客户编号」，该表应使用哪一列匹配？'}
  const other={...split,id:'q_progress_2',question:split.question.replace('S2','S3')}
  const submit=(confirmed,q,choice)=>combineRules(confirmed,answerRules([q],{[q.id]:{selected:[choice],custom:''}}))
  const first=submit([],column,'客户名称')
  assert.deepEqual(remainingQuestions([column,split,other],first),[split,other])
  const second=submit(first,split,'买方编号')
  assert.deepEqual(remainingQuestions([column,{...split,id:'different',question:split.question.replace('？','? ')},other,other],second),[other])
  assert.deepEqual(remainingQuestions([column,split,other],submit(second,other,'客户代码')),[])
})

test('restoring a pending mid-flight card retains its instructions and selected answers',t=>{
  const storage=new Map()
  Object.defineProperty(globalThis,'sessionStorage',{configurable:true,value:{
    setItem:(key,value)=>storage.set(key,value),getItem:key=>storage.get(key)
  }})
  t.after(()=>delete globalThis.sessionStorage)
  const checkpoint={engine:'design',stage:'delivery',round:2,
    instructions:{version:1,steps:[{op:'sort',name:'排序',from:'S1',column:'编号',order:'asc'}]},
    partialDelivery:{version:1,outputs:[{sheet:'清单',from:'排序'}]}}
  saveChat('pending',{messages:[],understood:['按编号排序'],clarification:{questions,checkpoint},answers})
  const restored=readChat('pending')
  assert.deepEqual(restored.clarification.checkpoint,checkpoint)
  assert.deepEqual(restored.answers,answers)
})
