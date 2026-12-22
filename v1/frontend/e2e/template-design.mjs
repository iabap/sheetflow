import assert from 'node:assert/strict'
import path from 'node:path'
import {readFile} from 'node:fs/promises'
import {createServer} from 'node:http'
import {once} from 'node:events'

// Only the inference endpoint is simulated. The UI must request a model reply
// for every workbook, and trial + apply still run against the uploaded POI fixtures.
export async function verifyGenericDesign(page,evidence){
  const btn=name=>page.getByRole('button',{name,exact:true})
  const card=page.locator('.thread .clarify-card'),paper=page.locator('.final-view .paper')
  const historyCards=page.locator('.thread .decision-history .decision-card')
  const requests=[],dialogs=[],inference=[],questionReviews=[]
  const url=new URL(page.url()).origin
  assert.match(url,/^http:\/\/127\.0\.0\.1:\d+$/)
  assert.notEqual(new URL(url).port,'18766')
  const csrf=await (await page.request.get(url+'/api/csrf')).json()
  const headers={[csrf.headerName]:csrf.token}
  const ask=(question,options,recommendedOption)=>({
    version:1,goal:'按文件结构填写',scope:'unknown',rules:[],process:'direct',
    questions:[{question,options,...(recommendedOption?{recommendedOption,reason:'各份内部的抬头一致。'}:{})}]})
  const plan=(from,targets,by,steps=[],answered=true)=>[
    {version:1,goal:'按提交的要求填写',scope:by?'split':'single',rules:['保留明细粒度'],process:steps.length?'rows':'direct',...(!answered?{questions:[]}:{})},
    ...(steps.length?[{version:1,steps}]:[]),
    {version:1,outputs:[],fills:targets.map(([cell,column,mode='rows'])=>({at:'P1!'+cell,from,column,mode})),
      ...(by?{split:{from,by}}:{})}
  ]
  const join={name:'明细',from:'S1',op:'join',right:'S2',on:[{left:'货号',right:'货号'}],relation:'manyToOne'}
  const lookup=plan('明细',[['A5','货号'],['B5','名称'],['C5','数量'],['C6','数量','sum']],null,[join])
  const missing={name:'最终排序',from:'数量排序',op:'sort',column:'缺失排序码',order:'asc'}
  const failedLookup=[
    lookup[0],
    {version:1,steps:[join,{name:'数量排序',from:'明细',op:'sort',column:'数量',order:'numDesc'},missing]},
    {version:1,step:missing} // The single-step correction still references an unknown column.
  ]
  const groupIntent={version:1,scope:'split',process:'independent',goal:'按组生成 3 份文件',rules:['按组分别展示明细']}
  const groupFills={version:1,fills:{
    'P1!A2':{from:'S2',column:'货号',mode:'rows'},
    'P1!B2':{from:'S2',column:'数量',mode:'rows'},
    'P1!B3':{from:'S2',column:'数量',mode:'sum'}
  }}
  const unusable={version:1,goal:'按要求填写',scope:'single',rules:[],process:'direct',
    unexpectedMapping:'不能带进下一轮'}
  const malformed={...unusable,questions:[]}
  const edit=changes=>({mode:'propose',message:'请核对变更',...changes})
  const sort=input=>({name:'排序',op:'sort',input,field:'数量',fn:'numAsc'})
  const filter=arg=>({name:'筛选',op:'filter',input:'库存',field:'数量',constant:true,fn:'gte',arg})
  const invalid=edit({steps:[{name:'新数量',op:'formula',input:'排序',as:'折后',arg:'[不存在的列]*2'}]})
  const replies={
    iteration:[
      ...plan('S1',[['A2','货号'],['B2','数量'],['B3','数量','sum']],null,[],false),
      edit({steps:[sort('库存')],bindings:[['A2','货号'],['B2','数量'],['B3','数量','sum']].map(
        ([cell,field,mode='rows'])=>({sheet:'清单',cell,input:'排序',field,mode}))}),
      edit({steps:[sort('筛选'),filter('3')]}),
      invalid,invalid,
      edit({steps:[filter('4')]}),
      edit({steps:[sort('库存')],remove:{steps:['筛选']}})
    ],
    form:plan('S1',[['B3','仓库','first']],null,[],false),
    replyFormat:[malformed,malformed,
      ...plan('S1',[['A2','货号'],['B2','数量'],['B3','数量','sum']],null,[],false)],
    scope:[
      ask('部门有 2 个不同值，如何填写？',['按部门分开','合成一份取首行']),
      ...plan('S1',[['B1','部门','first'],['A4','事项'],['B4','费用']],'部门')
    ],
    splitRecovery:[
      {version:1,goal:'按部门填写费用明细',scope:'unknown',rules:[],process:'direct',questions:[
        {question:'文件按什么范围生成？',options:['合成一份','按部门分别生成'],recommendedOption:'按部门分别生成',reason:'有两个非空部门，模板抬头只能填写一个部门。'},
        {question:'文件名怎样区分部门？',options:['只用部门','序号后加部门'],recommendedOption:'',reason:''},
        {question:'同一部门的多条事项如何列出？',options:['只列合计','逐行列出'],recommendedOption:'',reason:''},
        {question:'费用列填什么？',options:['逐行填费用','重复填部门合计'],recommendedOption:'',reason:''}
      ]},
      ...plan('S1',[['B1','部门','first'],['A4','事项'],['B4','费用']],'部门')
    ],
    headers:[
      {...ask('如何处理变化的抬头？',['合成一份','按工单号生成 3 份'],'按工单号生成 3 份'),
        message:'模型的附加说明',confidence:0.85},
      ...plan('S1',[['B1','工单号','first'],['D1','班组','first'],['A4','工序'],['B4','工时']],'工单号')
    ],
    sources:[
      ask('货号和数量都存在，取哪张？',['库存甲','库存乙']),
      unusable,unusable,
      ...plan('S2',[['A2','货号'],['B2','数量'],['B3','数量','sum']])
    ],
    grouping:[
      {...groupIntent,questions:[]},
      groupIntent,
      {version:1,primary:'S1',tables:[{from:'S1',conditions:[],by:'档案号',skipBlank:true},
        {from:'S2',conditions:[],by:'代号',skipBlank:true}]},
      groupFills,
      groupIntent,
      {version:1,tables:[{from:'S1',conditions:[]},{from:'S2',conditions:[]}]},
      groupFills
    ],
    lookup:[
      ask('是否补充名称？',['从目录匹配货号，保留出库 3 行','不补充']),
      ...failedLookup,...failedLookup,
      ...lookup
    ]
  }
  replies.manualRecommendations=[replies.splitRecovery[0]]
  // Additional recommendation checks do not consume the intent, calculation
  // or delivery replies, including when every answer remains undecided.
  function reviewQuestions(keys,properties){
    const reply=properties.version?{version:1}:{}
    const recommendations={}
    if(current==='splitRecovery'||current==='manualRecommendations'){
      recommendations.Q2={choice:'A',reason:'部门列有两个不同的非空值，按部门即可区分文件。'}
      recommendations.Q4={choice:'费用',reason:'模板的事项和费用在同一明细行，源表每条事项都有费用。'}
      if(current==='manualRecommendations'&&questionReviews.length===2)
        recommendations.Q3={choice:'B',reason:'模板预留了事项和费用两列明细，逐行列出可以保留各项费用。'}
    }
    for(const key of keys)reply[key]=recommendations[key]||{choice:'?',reason:'依据不足，请确认是只需合计还是逐行展示。'}
    return reply
  }
  let current,modelId
  let maskedForm=false
  const model=createServer(async(req,res)=>{
    let bytes=''
    for await(const chunk of req)bytes+=chunk
    const {messages,model,format}=JSON.parse(bytes)
    const keys=Object.keys(format?.properties||{}).filter(k=>/^Q\d+$/.test(k)).sort()
    let reply
    if(keys.length){
      questionReviews.push({messages,model,format,keys})
      reply=reviewQuestions(keys,format.properties)
    }else{
      inference.push({messages,model,format})
      reply=replies[current]?.[inference.length-1]
      if(maskedForm&&inference.length===2){
        // Echo only the column identifier actually offered to the model.
        const column=format?.properties?.fills?.items?.properties?.column?.enum?.[0]
        reply=plan('S1',[['B3',column,'first']],null,[],false)[1]
      }
    }
    res.setHeader('Content-Type','application/json')
    if(!reply){res.writeHead(503);res.end('{}');return}
    res.end(JSON.stringify({message:{role:'assistant',content:JSON.stringify(reply)}}))
  })
  model.listen(0,'127.0.0.1')
  await once(model,'listening')
  async function removeTestModel(){
    if(modelId){
      const response=await page.request.delete(url+'/api/models/'+modelId,{headers})
      assert.ok(response.ok(),await response.text())
      modelId=null
    }
  }
  const capture=req=>{if(req.url().includes('/api/flows/agent?'))requests.push(req.postDataJSON())}
  const dialog=d=>dialogs.push(d.message())
  page.on('request',capture)
  page.on('dialog',dialog)
  let checkParallel=true
  const start=async(name,files,goal='',fixture=name)=>{
    current=name
    requests.length=inference.length=questionReviews.length=0
    dialogs.length=0
    const upload=()=>page.getByLabel('批量导入数据文件').setInputFiles(files.map(([name,rows])=>({
      name:name+'.csv',mimeType:'text/csv',buffer:Buffer.from(rows)
    })))
    const template=path.join(evidence,'..','ui-fixtures','design-'+fixture+'.xlsx')
    if(checkParallel){
      checkParallel=false
      let release
      const gate=new Promise(resolve=>{release=resolve})
      await page.route('**/api/flows/inspect',async route=>{await gate;await route.continue()},{times:1})
      try{
        await upload()
        for(const label of ['添加输出模板','添加历史成品'])assert.ok(await page.getByLabel(label).isEnabled())
        const drop=async(index,name,data)=>page.locator('.attachments .options').nth(index).evaluate(async(el,[name,data])=>{
          const dataTransfer=new DataTransfer()
          dataTransfer.items.add(new File([new Uint8Array(data)],name))
          for(const type of ['dragover','drop']){
            const event=new DragEvent(type,{dataTransfer,bubbles:true,cancelable:true})
            if(el.dispatchEvent(event))throw Error('browser default not prevented')
            await Promise.resolve()
            if(el.classList.contains('dragging')!==(type==='dragover'))throw Error('unexpected drop highlight')
          }
        },[name,[...data]])
        await drop(0,'invalid.csv',[1])
        await page.locator('.attachments [role=alert]').waitFor()
        await drop(0,'layout.xlsx',await readFile(template))
        await drop(1,'previous.zip',[1])
        await btn('移除成品').click()
        await btn('预览版式').waitFor()
        assert.ok(await btn('让助手生成方案').isDisabled())
      }finally{release()}
    }else{
      await upload()
      await page.locator('.entry').nth(files.length-1).waitFor()
      await page.getByLabel('添加输出模板').setInputFiles(template)
    }
    await page.locator('.entry').nth(files.length-1).waitFor()
    await btn('预览版式').waitFor()
    if(goal)await page.getByLabel('处理要求').fill(goal)
    await btn('让助手生成方案').click()
    await page.locator('.thread .clarify-card,.thread .proposal .check,.thread .bad,.thread .reply-failed,.thread .trace[open]').first().waitFor({timeout:modelId?15000:150000})
    assert.equal(requests[0].state.fullLayout,!goal)
    if(modelId){
      assert.equal(requests[0].state.modelId,modelId)
      assert.equal(inference.length,['form','replyFormat','iteration'].includes(current)?2:1)
      if(['scope','sources','lookup'].includes(current))assert.deepEqual(questionReviews.map(r=>r.keys),[['Q1']])
      if(['headers','grouping'].includes(current))assert.equal(questionReviews.length,0)
      assert.equal(requests[0].state.designVersion,1)
      assert.ok(inference[0].format.properties.goal)
      assert.equal(inference[0].model,'sheetflow-test-inference')
      const prompt=JSON.stringify(inference[0].messages)
      assert.match(prompt,/sourceFacts/)
      assert.match(prompt,/fieldMatches/)
      assert.doesNotMatch(prompt,/西区库|隐私客户|useExample|FBL5N|已发货合同/)
      if(current==='grouping')assert.match(await card.locator('.model-origin').innerText(),/本地统计.*sheetflow-test-inference/)
      else if(current!=='replyFormat')await page.locator('.model-origin').getByText('由 sheetflow-test-inference 生成',{exact:true}).waitFor()
    }
    assert.equal(await page.locator('dialog[open]').count(),0)
    if(!goal)assert.equal(await page.locator('.thread .confirmed').count(),0)
  }
  async function apply(count){
    await page.locator('.thread .check b').waitFor()
    assert.equal(await card.count(),0)
    assert.equal(await page.locator('dialog[open]').count(),0)
    assert.equal(requests.length,count)
    if(count>1&&current!=='replyFormat'){
      assert.ok(requests[1].state.forcePropose)
      assert.equal(requests[1].state.confirmed.length,1)
      const [decision]=requests[1].state.decisions.items
      assert.ok(decision.answer)
      assert.match(JSON.stringify(inference[1].messages),/已确认口径/)
      const context=JSON.parse(inference[1].messages[1].content)
      assert.deepEqual(context['已确认口径'],[decision])
      assert.ok(!JSON.stringify(context['用户要求']).includes(decision.question))
    }
    for(const {state} of requests)for(const key of ['designAnswers','confirmedPatch','designExample','autoDesign'])
      assert.equal(Object.hasOwn(state,key),false)
    if(modelId){
      assert.equal(inference.length,replies[current].length)
      if(current==='lookup')assert.ok(inference.at(-2).format.properties.steps)
      assert.ok(inference.at(-1).format.properties.fills)
      assert.match(JSON.stringify(inference.at(-1).messages),/tables/)
      assert.equal(await page.locator('.design-summary').count(),1)
      if(current==='lookup')assert.match(await page.locator('.step-count').innerText(),/3 行/)
      assert.equal(await page.locator('.model-origin').innerText(),'由 sheetflow-test-inference 生成')
    }
    assert.deepEqual(dialogs,[])
    assert.equal(await page.locator('.delivery .format').getByText(/0 处标注/).count(),1)
    await btn('应用并试算').click()
    await paper.waitFor()
  }
  async function reset(){
    await btn('← 新建任务').click()
    await btn('进入工作台').waitFor()
  }
  try{
    const response=await page.request.post(url+'/api/models',{headers,data:{name:'隔离测试',provider:'OLLAMA',
      modelName:'sheetflow-test-inference',baseUrl:'http://127.0.0.1:'+model.address().port,isDefault:true}})
    assert.ok(response.ok(),await response.text())
    modelId=(await response.json()).id
    const settings=page.locator('dialog[open].mask-settings')
    const terms=settings.getByLabel('自定义脱敏词',{exact:true})
    const saveTerms=async value=>{
      await terms.fill(value)
      await settings.getByRole('button',{name:'保存规则',exact:true}).click()
      await settings.waitFor({state:'hidden'})
    }
    await btn('脱敏规则').first().click()
    await terms.waitFor()
    const previousSize=page.viewportSize()
    await settings.screenshot({path:path.join(evidence,'personal-masking.png')})
    await page.setViewportSize({width:390,height:760})
    assert.ok(await settings.evaluate(d=>{
      const bounds=d.getBoundingClientRect()
      const body=d.querySelector('.mask-body')
      const save=d.querySelector('footer .primary').getBoundingClientRect()
      return bounds.left>=0&&bounds.right<=innerWidth&&body.scrollWidth<=body.clientWidth&&save.bottom<=innerHeight
    }))
    await settings.screenshot({path:path.join(evidence,'personal-masking-mobile.png')})
    await page.setViewportSize(previousSize)
    await settings.getByText('查看内置筛选规则',{exact:true}).click()
    await settings.getByText(/每表最多 8 列/).waitFor()
    await terms.fill('仓库')
    await settings.getByText('预览替换效果',{exact:true}).click()
    await settings.getByLabel('脱敏预览文本').fill('仓库、仓库编号')
    assert.equal(await settings.locator('.mask-example p').innerText(),'〔隐藏1〕、〔隐藏1〕编号')
    await saveTerms('仓库')
    maskedForm=true
    await start('form',[['清点','仓库,品名\n西区库,苹果\n西区库,梨']])
    maskedForm=false
    for(const {messages,format} of inference)assert.doesNotMatch(JSON.stringify({messages,format}),/仓库/)
    const alias=inference[1].format.properties.fills.items.properties.column.enum[0]
    assert.ok(typeof alias==='string'&&alias.length>0&&alias!=='品名')
    assert.equal(JSON.parse(inference[1].messages[1].content).tables.S1.columns[0],alias)
    await apply(1)
    await paper.getByText('西区库',{exact:true}).waitFor()
    await reset()
    await btn('脱敏规则').first().click()
    await terms.waitFor()
    assert.equal(await terms.inputValue(),'')
    assert.equal(await settings.getByLabel('脱敏预览文本').inputValue(),'')
    await settings.getByRole('button',{name:'显示原文',exact:true}).click()
    assert.equal(await terms.inputValue(),'仓库')
    await saveTerms('')
    await start('form',[['清点','仓库,品名\n西区库,苹果\n西区库,梨']])
    assert.ok(inference[1].format.properties.fills.items.properties.column.enum.includes('仓库'))
    console.log('PASS custom masking / model messages and schema / restored preview / clear via settings')
    assert.match(await page.locator('.proposal').innerText(),/保留原样 说明/)
    await apply(1)
    await paper.getByText('西区库',{exact:true}).waitFor()
    assert.ok(!JSON.stringify(requests).includes('西区库'))
    await reset()
    await start('replyFormat',[['库存','货号,数量\nA,4\nB,3']],'','sources')
    const issue=page.locator('.thread .reply-failed')
    assert.equal(await issue.count(),1)
    assert.match(await issue.innerText(),/文件和要求都已保留/)
    assert.doesNotMatch(await page.locator('.thread').innerText(),/version|questions|试跑未通过|异常|不能带进下一轮/)
    assert.equal(await page.locator('.thread .proposal,.thread .excel-check,.thread .trace,.thread .bad').count(),0)
    assert.equal(await btn('应用并试算').count(),0)
    assert.equal(await btn('重试上次要求').count(),0)
    assert.equal(requests.length,1)
    assert.deepEqual(inference[1].messages[1],inference[0].messages[1])
    assert.doesNotMatch(JSON.stringify(inference[1].messages),/不能带进下一轮/)
    await btn('重新生成').click()
    await apply(2)
    assert.deepEqual(requests[1].messages.map(m=>m.content),requests[0].messages.map(m=>m.content))
    assert.match(await paper.innerText(),/合计\s+7/)
    await reset()
    assert.match(await page.locator('#initial-requirements').innerText(),/各表按哪些列匹配.*不必等助手逐项追问/)
    await start('iteration',[['库存','货号,数量\nA,4\nB,3']],'','sources')
    const input=page.getByLabel('给模板助手的要求')
    const guidance=page.locator('#assistant-requirements')
    await guidance.waitFor()
    assert.match(await guidance.innerText(),/如何筛选和计算.*可以分次补充/)
    async function follow(text,error=false){
      const count=requests.length
      await input.fill(text)
      assert.ok(await guidance.isVisible())
      const sent=page.waitForResponse(r=>r.url().includes('/api/flows/agent?')&&r.request().method()==='POST')
      await input.press('Enter')
      await sent
      await page.locator(error?'.thread .check .bad':'.thread .check b').waitFor({timeout:10000})
      assert.equal(await input.inputValue(),'')
      assert.equal(requests.length,count+1)
      const last=requests.at(-1)
      assert.doesNotMatch(JSON.stringify(last.messages),/不必等助手逐项追问/)
      assert.ok(last.state.workspaceId)
      assert.equal(last.state.imported,false)
      assert.equal(last.state.forcePropose,false)
      return last
    }
    await follow('数量从小到大排列')
    assert.equal(requests[1].state.plan.bindings.length,3)
    assert.notEqual(requests[0].state.workspaceId,requests[1].state.workspaceId)
    await input.fill('继续修改')
    await btn('收起').click()
    await btn('模板助手').click()
    await btn('应用并试算').waitFor()
    assert.equal(await input.inputValue(),'继续修改')
    assert.equal(requests.length,2)
    await follow('排序前加一道筛选，只保留数量至少为 3 的行')
    assert.equal(requests[2].state.plan.steps[0].name,'排序')
    const failed=await follow('增加一列折后数',true)
    assert.deepEqual(failed.state.plan.steps.map(s=>s.name),['筛选','排序'])
    assert.equal(inference.length,6)
    assert.match(await page.locator('.thread .check .bad').innerText(),/第 3 步.*第 2 步.*货号、数量/)
    await btn('恢复上次试算通过的方案').waitFor()
    const corrected=await follow('取消折后数，把数量下限改成 4')
    assert.equal(corrected.messages.at(-1).content,'增加一列折后数\n取消折后数，把数量下限改成 4')
    assert.equal(corrected.state.workspaceId,failed.state.workspaceId)
    assert.equal(corrected.state.plan.steps.length,2)
    await btn('应用并试算').click()
    await paper.waitFor()
    assert.match(await paper.innerText(),/合计\s+4/)
    const after=await follow('取消筛选，仍然保留排序')
    assert.equal(after.state.plan.steps[0].arg,'4')
    assert.match(await page.locator('.proposal').innerText(),/移除加工步骤 · 筛选/)
    await btn('应用并试算').click()
    await paper.getByText('B',{exact:true}).waitFor()
    assert.match(await paper.innerText(),/合计\s+7/)
    assert.deepEqual(dialogs,[])
    console.log('PASS verified follow-ups before apply / insert prerequisite / formula failure / retain correction / delete after apply')
    await reset()
    await start('scope',[['开支','部门,事项,费用\n研究,培训,60\n销售,出差,80\n研究,调研,50']])
    await card.getByText(/2 个不同值/).waitFor()
    await card.locator('.opt-chip').first().click()
    await btn('收起').click()
    await btn('模板助手').click()
    await card.waitFor()
    assert.equal(await card.locator('.opt-chip[aria-pressed=true]').count(),1)
    assert.equal(requests.length,1)
    await btn('提交回答').click()
    await apply(2)
    const preview=page.getByLabel('预览文件',{exact:true})
    assert.equal(await preview.locator('option').count(),2)
    await paper.getByText('调研',{exact:true}).waitFor()
    assert.doesNotMatch(await paper.innerText(),/出差/)
    await preview.selectOption('1')
    await paper.getByText('出差',{exact:true}).waitFor()
    assert.doesNotMatch(await paper.innerText(),/培训|调研/)
    const rulesTab=page.locator('.assistant .tabs').getByRole('button',{name:/处理规则/})
    const auditTab=page.locator('.assistant .tabs').getByRole('button',{name:/试算核对/})
    await rulesTab.click()
    const panel=page.locator('.rules-pane')
    await panel.locator('.note .answer').filter({hasText:'按部门分开'}).waitFor()
    const firstNote=panel.locator('.note').first()
    assert.ok(!await firstNote.locator('.expanded').isVisible())
    await firstNote.locator('summary').click()
    assert.match(await firstNote.innerText(),/原问题.*如何填写/)
    await firstNote.getByRole('button',{name:'编辑',exact:true}).click()
    assert.equal(await page.getByLabel('要求内容',{exact:true}).inputValue(),'按部门分开')
    await btn('保存要求').click()
    await btn('＋ 添加要求').click()
    await page.getByLabel('要求内容',{exact:true}).fill('按部门分别列示')
    await btn('保存要求').click()
    const note=panel.locator('.note').filter({hasText:'按部门分别列示'})
    await note.locator('summary').click()
    await note.getByRole('button',{name:'固定',exact:true}).click()
    assert.ok(await note.getByRole('button',{name:'移除'}).isDisabled())
    const openNaming=async()=>{
      await panel.locator('[data-group="files"]>summary').click()
      await panel.locator('[data-group="files"] .setting>summary').filter({hasText:'文件名'}).click()
    }
    await openNaming()
    await btn('锁定文件名').click()
    assert.ok(await btn('修改文件名').isDisabled())
    await panel.locator('[data-group^="bind:"]>summary').first().click()
    await panel.locator('.setting>summary').filter({hasText:'A4'}).first().click()
    await page.locator('.rules-pane button[aria-label^="定位"][aria-label$="A4"]').click()
    await page.locator('.layout-editor .viewport button[aria-pressed=true]').waitFor()
    await btn('对话').click()
    replies.scope.push({pattern:'{分组}-新名称'})
    const blocked=await follow('只改文件名，分组后加新名称',true)
    assert.equal(blocked.state.locks[0].type,'pattern')
    assert.ok(blocked.state.lockedNotes.includes('按部门分别列示'))
    assert.match(await page.locator('.check .bad').innerText(),/锁定/)
    assert.ok(await btn('应用并试算').isDisabled())
    await rulesTab.click()
    await openNaming()
    await btn('解锁文件名').click()
    await btn('修改文件名').click()
    await page.getByLabel('核对方式',{exact:true}).selectOption('deep')
    replies.scope.push({pattern:'{序号:02} {分组}',steps:[filter('4')],remove:{split:true}},{issues:[]})
    const rename=await follow('序号补足两位，空格后接部门')
    assert.equal(rename.state.onlyEdit.type,'pattern')
    assert.equal(rename.state.modelReview,true)
    assert.ok(inference.at(-2).format.properties.pattern)
    assert.ok(inference.at(-1).format.properties.issues)
    assert.doesNotMatch(JSON.stringify(inference.at(-1).messages),/销售|研究|出差|调研|培训/)
    assert.match(await page.locator('.thread .impact').innerText(),/本轮只改文件名[\s\S]*01 研究.xlsx/)
    await auditTab.click()
    assert.match(await page.locator('.audit').innerText(),/2 份[\s\S]*3 行/)
    await page.locator('.audit .review summary').click()
    assert.match(await page.locator('.audit').innerText(),/未发现明确的规则冲突/)
    await btn('查看建议预览').click()
    await page.locator('dialog.candidate .paper').waitFor()
    await btn('返回核对').click()
    await btn('对话').click()
    await btn('应用并试算').click()
    await paper.waitFor()
    assert.deepEqual(await preview.locator('option').allTextContents(),['01 研究.xlsx','02 销售.xlsx'])
    assert.deepEqual(dialogs,[])
    console.log('PASS rule editing and locking / jump to fill / reject protected change / limited rename / local audit and model review')
    const [archive]=await Promise.all([page.waitForEvent('download'),btn('导出 ZIP').click()])
    const sample=path.join(evidence,'reference-changes.zip')
    await archive.saveAs(sample)
    await page.locator('.assistant input[type=file]').setInputFiles(sample)
    await page.getByLabel('核对方式',{exact:true}).selectOption('auto')
    replies.scope.push({pattern:'{分组}-清单'})
    const compared=await follow('修改文件名，部门后加清单')
    assert.equal(compared.state.deepReview,true)
    assert.equal(compared.state.modelReview,false)
    assert.equal(compared.state.plan.assistantRules,undefined)
    assert.doesNotMatch(JSON.stringify(inference.at(-1).messages),/研究|销售|培训|调研|出差|\.zip/)
    await auditTab.click()
    const reportPane=page.locator('.audit')
    await page.locator('.assistant').screenshot({path:path.join(evidence,'audit-comparison.png')})
    assert.match(await reportPane.innerText(),/参考成品比对[\s\S]*文件名一致 0 \/ 2 份/)
    assert.match(await reportPane.innerText(),/成品工作表 · 1 张/)
    assert.ok(!dialogs.length)
    console.log('PASS actual ZIP upload / compared against staged names / file and row privacy')
    await reset()
    await start('splitRecovery',[['部门开支','部门,事项,费用\n研究,培训,60\n销售,出差,80\n研究,调研,50\n,待归属,17']],'','scope')
    const questions=card.locator('.clarify-question')
    assert.deepEqual(questionReviews.map(r=>r.keys),[['Q2','Q3','Q4']])
    assert.equal(questionReviews[0].model,'sheetflow-test-inference')
    assert.deepEqual(questionReviews[0].format.properties.Q4.properties.choice.enum,['费用','部门','?'])
    assert.doesNotMatch(JSON.stringify(questionReviews[0].messages),/研究|销售|培训|出差|调研|待归属/)
    assert.equal(await questions.count(),4)
    for(const i of [0,1,3]){
      assert.equal(await questions.nth(i).locator('.opt-chip.recommended .rec-tag').count(),1)
      assert.ok((await questions.nth(i).locator('.reason').innerText()).trim())
    }
    assert.equal(await questions.nth(2).locator('.rec-tag').count(),0)
    assert.deepEqual(await card.locator('.opt-chip.recommended span:not(.opt-check)').allTextContents(),
      ['按部门分别生成','只用部门','逐行填费用'])
    assert.match(await card.locator('.rec-hint').innerText(),/可采纳 3 项.*第 3 题需你判断/)
    assert.match(await questions.nth(2).innerText(),/依据不足/)
    await questions.nth(1).locator('.opt-chip').filter({hasText:'序号后加部门'}).click()
    await questions.nth(2).locator('.opt-chip').filter({hasText:'逐行列出'}).click()
    await card.locator('.rec-all').click()
    const chosen=['按部门分别生成','序号后加部门','逐行列出','逐行填费用']
    const selections=card.locator('.opt-chip[aria-pressed=true] span:not(.opt-check)')
    assert.deepEqual(await selections.allTextContents(),chosen)
    assert.equal(requests.length,1)
    await btn('提交回答').click()
    const splitRecovery=page.locator('.thread .split-recovery')
    await splitRecovery.waitFor()
    assert.equal(await historyCards.count(),0)
    assert.doesNotMatch((await page.locator('.thread>p').allTextContents()).join('\n'),/文件按什么范围生成|按部门分别生成/)
    assert.deepEqual(await selections.allTextContents(),chosen)
    assert.equal(requests.length,2)
    assert.deepEqual(requests[1].state.decisions.items.map(item=>item.answer),chosen)
    assert.deepEqual(JSON.parse(inference[1].messages[1].content)['已确认口径'],requests[1].state.decisions.items)
    assert.equal(inference.length,3)
    assert.match(await splitRecovery.innerText(),/部门/)
    assert.match(await splitRecovery.innerText(),/1\s*行/)
    assert.doesNotMatch(await page.locator('.thread').innerText(),/SPLIT_EMPTY|DESIGN_INVALID|split\.(?:input|keys)|不要将其他表的列名/)
    assert.match(await splitRecovery.innerText(),/预计生成 2 份文件/)
    const tryLocal=splitRecovery.getByRole('button',{name:'按此方案试算',exact:true})
    await btn('收起').click()
    await btn('模板助手').click()
    await tryLocal.waitFor()
    assert.equal(await historyCards.count(),0)
    assert.deepEqual(await selections.allTextContents(),chosen)
    await questions.nth(0).locator('.opt-chip').first().click()
    assert.equal(await tryLocal.count(),0)
    await questions.nth(0).locator('.opt-chip').last().click()
    await tryLocal.click()
    await page.locator('.thread .check b').waitFor()
    assert.equal(await historyCards.count(),4)
    for(const [i,text] of chosen.entries())
      assert.ok((await historyCards.nth(i).locator('.decision-answer').innerText()).includes(text))
    await btn('应用并试算').click()
    await paper.getByText('调研',{exact:true}).waitFor()
    assert.equal(await preview.locator('option').count(),2)
    assert.doesNotMatch(await paper.innerText(),/出差|待归属/)
    await preview.selectOption('1')
    await paper.getByText('出差',{exact:true}).waitFor()
    assert.doesNotMatch(await paper.innerText(),/培训|调研|待归属/)
    assert.equal(requests.length,2)
    assert.equal(inference.length,3)
    assert.equal(questionReviews.length,1)
    assert.deepEqual(dialogs,[])
    console.log('PASS per-question recommendations / manual answers retained / blank split key repaired locally without another model call')
    await reset()
    await start('manualRecommendations',[['部门开支','部门,事项,费用\n研究,培训,60\n销售,出差,80\n研究,调研,50']],'','scope')
    const titles=questions.locator('b')
    const options=card.locator('.opt-chip span:not(.opt-check)')
    const originalTitles=await titles.allTextContents(),originalOptions=await options.allTextContents()
    assert.equal(originalTitles.length,4)
    assert.deepEqual(questionReviews.map(r=>r.keys),[['Q2','Q3','Q4']])
    assert.equal(await questions.nth(2).locator('.rec-tag').count(),0)
    await questions.nth(1).locator('.opt-chip').filter({hasText:'序号后加部门'}).click()
    await btn('补齐推荐').click()
    await questions.nth(2).locator('.opt-chip.recommended .rec-tag').waitFor()
    assert.equal(requests.length,2)
    const pendingReview=requests[1].state.reviewQuestions
    assert.ok(Array.isArray(pendingReview))
    assert.deepEqual(pendingReview.map(q=>q?.question??null),[null,null,'同一部门的多条事项如何列出？',null])
    assert.deepEqual(pendingReview[2].options,['只列合计','逐行列出'])
    assert.equal(inference.length,1)
    assert.deepEqual(questionReviews.map(r=>r.keys),[['Q2','Q3','Q4'],['Q3']])
    assert.deepEqual(await titles.allTextContents(),originalTitles)
    assert.deepEqual(await options.allTextContents(),originalOptions)
    assert.deepEqual(await selections.allTextContents(),['序号后加部门'])
    assert.equal(await card.locator('.rec-tag').count(),4)
    await card.locator('.rec-all').click()
    assert.deepEqual(await selections.allTextContents(),chosen)
    assert.equal(requests.length,2)
    assert.equal(inference.length,1)
    assert.equal(questionReviews.length,2)
    assert.deepEqual(dialogs,[])
    console.log('PASS manual recommendation refresh checks only outstanding questions and preserves choices')
    await reset()
    await start('headers',[['派工','工单号,班组,工序,工时\nO1,甲,清点,1\nO1,甲,装车,2\nO2,乙,卸货,1\nO3,乙,包装,1']])
    assert.equal(await card.locator('.opt-chip').count(),2)
    assert.equal(await card.locator('.opt-chip').first().locator('.rec-tag').count(),0)
    assert.match(await card.locator('.opt-chip').last().innerText(),/工单号.*3 份[\s\S]*推荐/)
    assert.equal(await card.locator('.reason').innerText(),'各份内部的抬头一致。')
    await btn('用推荐补齐并试算').click()
    await apply(2)
    assert.match(requests[1].state.confirmed[0],/按工单号生成 3 份/)
    assert.doesNotMatch(requests[1].state.confirmed[0],/合成一份/)
    assert.equal(await preview.locator('option').count(),3)
    await paper.getByText('装车',{exact:true}).waitFor()
    await preview.selectOption('1')
    await paper.getByText('卸货',{exact:true}).waitFor()
    await paper.getByText('O2',{exact:true}).waitFor()
    assert.doesNotMatch(await paper.innerText(),/装车|包装/)
    await reset()
    await start('sources',[['库存甲','货号,数量,产地\nA,2,广东'],['库存乙','货号,数量,负责人\nA,3,甲\nB,4,乙']])
    assert.equal(await card.locator('.rec-all,.rec-tag').count(),0)
    assert.ok(await btn('提交回答').isDisabled())
    await card.locator('.opt-chip').filter({hasText:'库存乙'}).click()
    await btn('提交回答').click()
    await issue.waitFor()
    assert.match(await issue.innerText(),/文件和回答都已保留/)
    assert.equal(await historyCards.count(),0)
    assert.match(await card.locator('[aria-pressed=true]').innerText(),/库存乙/)
    assert.equal(await btn('重试本次回答').count(),0)
    await btn('重新生成').click()
    await apply(3)
    assert.equal(await historyCards.count(),1)
    assert.match(await historyCards.locator('.decision-answer').innerText(),/库存乙/)
    assert.deepEqual(requests[2].state.decisions,requests[1].state.decisions)
    assert.match(await paper.innerText(),/合计\s+7/)
    await reset()
    console.log('PASS extra reply metadata / one automatic recovery / one clear retry / keeps original answers')
    await start('grouping',[['档案','档案号,编号,目标\nQ1,A,2\nQ1,A,3\nQ2,A,4\nQ3,B,5'],
      ['取货','代号,货号,数量\nA,甲,2\nA,乙,3\nB,丙,4']],'按组生成 3 份文件','sources')
    const choices=card.locator('.opt-chip'),repeated=choices.nth(2)
    assert.equal(await choices.count(),3)
    assert.equal(await card.locator('.opt-chip[aria-pressed=true]').count(),0)
    assert.match(await repeated.innerText(),/重复列出/)
    assert.equal(await repeated.locator('.rec-tag').count(),1)
    await card.locator('.rec-all').click()
    assert.equal(await repeated.getAttribute('aria-pressed'),'true')
    assert.equal(await card.locator('.opt-chip[aria-pressed=true]').count(),1)
    assert.equal(requests.length,1)
    assert.equal(inference.length,1)
    await choices.first().click()
    assert.equal(await repeated.getAttribute('aria-pressed'),'false')
    await btn('提交回答').click()
    const recovery=page.locator('.thread .group-recovery')
    await recovery.waitFor()
    assert.equal(await historyCards.count(),0)
    assert.equal(requests.length,2)
    assert.equal(requests[1].state.decisions.supplement,'')
    assert.match(requests[1].state.decisions.items[0].answer,/档案号/)
    assert.doesNotMatch(requests[1].state.decisions.items[0].answer,/重复列出/)
    assert.equal(await btn('应用并试算').count(),0)
    assert.equal(await btn('重试本次回答').count(),0)
    assert.ok(await btn('提交回答').isDisabled())
    await recovery.getByRole('button',{name:/重复列出/}).click()
    await apply(3)
    assert.equal(await historyCards.count(),1)
    assert.match(await historyCards.locator('.decision-answer').innerText(),/重复列出/)
    assert.equal(requests[2].state.decisions.items.length,1)
    assert.match(requests[2].state.decisions.items[0].answer,/重复列出/)
    assert.equal(requests[2].state.decisions.groupChoice,requests[2].state.decisions.items[0].answer)
    assert.equal(await preview.locator('option').count(),3)
    assert.match(await paper.innerText(),/合计\s+5/)
    await preview.selectOption('2')
    await paper.getByText('丙',{exact:true}).waitFor()
    assert.match(await paper.innerText(),/合计\s+4/)
    await preview.selectOption('1')
    await paper.getByText('乙',{exact:true}).waitFor()
    assert.match(await paper.innerText(),/合计\s+5/)
    await reset()
    console.log('PASS grouping recommendation requires confirmation / replace failed choice / three workbooks, shared rows counted once per group')
    await start('lookup',[['出库','货号,数量\nA,2\nA,4\nB,1'],['目录','货号,名称\nA,铅笔\nB,纸张']])
    await card.getByText(/保留.*3 行/).waitFor()
    const selected=card.locator('.opt-chip').first(),composer=page.getByLabel('给模板助手的要求')
    const supplement='保留重复的货号，数量按出库行填写。'
    await selected.click()
    await composer.fill(supplement)
    await composer.dispatchEvent('keydown',{key:'Enter',isComposing:true})
    assert.equal(await composer.inputValue(),supplement)
    await composer.press('Shift+Enter')
    assert.equal(await composer.inputValue(),supplement+'\n')
    await composer.press('Enter')
    assert.equal(await composer.inputValue(),'')
    await page.locator('.thread .check .bad').filter({hasText:/第 3 步.*缺失排序码/}).waitFor()
    const audit=page.locator('.thread .excel-check')
    assert.match(await audit.locator('summary').innerText(),/1 项异常/)
    await audit.locator('summary').click()
    assert.match(await audit.innerText(),/加工校验[\s\S]*第 3 步/)
    assert.equal(requests.length,2)
    assert.equal(inference.length,4)
    assert.ok(inference[3].format.properties.step)
    const repair=JSON.parse(inference[3].messages[1].content)
    assert.equal(repair.index,2)
    assert.equal(repair.actualInput.missingColumn,missing.column)
    assert.ok(repair.actualInput.columns.includes('数量'))
    assert.equal(await selected.getAttribute('aria-pressed'),'true')
    assert.equal(await composer.inputValue(),'')
    assert.equal(await page.locator('.thread p.user').filter({hasText:supplement}).count(),1)
    assert.equal(await historyCards.count(),0)
    assert.doesNotMatch((await page.locator('.thread>p').allTextContents()).join('\n'),/是否补充名称|从目录匹配货号/)
    assert.ok(await btn('提交回答').isEnabled())
    assert.ok(await btn('应用并试算').isDisabled())
    assert.equal(await page.locator('.thread .confirmed').count(),0)
    await btn('重试本次回答').click()
    await btn('重试本次回答').waitFor()
    assert.equal(await historyCards.count(),0)
    assert.equal(await page.locator('.thread p.user').filter({hasText:supplement}).count(),1)
    assert.equal(await composer.inputValue(),'')
    assert.equal(requests[2].state.decisions.supplement,supplement)
    assert.deepEqual(requests[2].state.decisions,requests[1].state.decisions)
    assert.deepEqual(requests[2].messages.map(m=>m.content),requests[1].messages.map(m=>m.content))
    const retry=JSON.parse(inference[4].messages[1].content)
    assert.deepEqual(retry['已确认口径'],requests[1].state.decisions.items)
    assert.deepEqual(retry['用户要求'].filter(text=>text===supplement),[supplement])
    const correction='商品名称取自目录。'
    await composer.fill(correction)
    await composer.press('Control+Enter')
    await apply(4)
    assert.equal(await historyCards.count(),1)
    assert.match(await historyCards.locator('.decision-answer').innerText(),/从目录匹配货号/)
    assert.equal(await page.locator('.thread p.user').filter({hasText:supplement}).count(),1)
    assert.equal(await page.locator('.thread p.user').filter({hasText:correction}).count(),1)
    assert.equal(requests[3].state.decisions.supplement,supplement+'\n'+correction)
    assert.equal(requests[3].state.decisions.latestSupplement,correction)
    assert.equal(requests[3].messages.filter(m=>m.content.includes(supplement)).length,1)
    assert.equal(await composer.inputValue(),'')
    assert.equal(await paper.getByText('铅笔',{exact:true}).count(),2)
    assert.equal(await paper.getByText('纸张',{exact:true}).count(),1)
    assert.match(await paper.innerText(),/合计\s+7/)
    await reset()
    console.log('PASS all designs call the selected model / single cell / pending choice restore / grouped headers / source ambiguity / lookup / retry after missing column / no modal')
    current='unavailable'
    requests.length=inference.length=questionReviews.length=0
    await btn('用这组文件重新生成方案').click()
    await page.getByText('已选 2 / 2 张表').waitFor()
    assert.equal(await page.getByLabel('处理要求').inputValue(),'')
    await btn('让助手生成方案').click()
    await page.locator('.thread').getByText(/HTTP 503/).waitFor()
    assert.equal(inference.length,1)
    assert.equal(requests.length,1)
    assert.equal(requests[0].state.layout.length,3)
    assert.deepEqual(requests[0].state.plan.steps,[])
    assert.deepEqual(requests[0].state.plan.bindings,[])
    assert.doesNotMatch(JSON.stringify(inference[0].messages),/有效底稿|逐合同计算余额|剔除重分类|useExample/)
    assert.equal(await page.locator('.clarify-card,.proposal,.model-origin,.confirmed').count(),0)
    console.log('PASS exact three-sheet example with model unavailable / no preset questions, proposal or false attribution')
    await btn('收起').click()
    await removeTestModel()
    await btn('模板助手').click()
    await page.locator('.thread').getByText(/上次选择的模型已不可用/).waitFor()
    await page.getByLabel('给模板助手的要求').fill('继续分析')
    await btn('发送要求').click()
    await page.locator('.thread').getByText(/上次选择的模型已不可用/).waitFor()
    assert.equal(requests.length,1)
    await reset()
    console.log('PASS restored chat does not switch models when the chosen model is gone')
    if((process.env.SHEETFLOW_TEST_AGENT??process.env.XZF_TEST_AGENT)==='1'){
      await start('form',[['仓储清单','仓库,品名\n中央库,文具\n中央库,蜡笔']])
      await apply(1)
      await paper.getByText('中央库',{exact:true}).waitFor()
      assert.ok(!JSON.stringify(requests).includes('中央库'))
      await reset()
      console.log('PASS generic designer / local model / blank request with a single matching header / no modal')
      await start('sources',[['盘点','货号,数量\nW07,3\nW12,1\nW29,4']],
        '先保留盘点中数量大于 2 的记录，再按数量数值降序。只输出“待发”。清单 A2 填货号，B2 填数量，均逐行展开。B3 填筛选后数量的合计。')
      assert.deepEqual(requests[0].state.onlyOutputs,['待发'])
      assert.deepEqual(requests[0].state.layout[0].directives,{A2:'fill',B2:'fill',B3:'fill'})
      await apply(1)
      const list=await paper.innerText()
      assert.match(list,/W29[\s\S]*W07[\s\S]*合计\s+7/)
      assert.doesNotMatch(list,/W12/)
      await reset()
      console.log('PASS generic designer / local model / filter, numeric sort, total / explicit output / no modal')
    }
  }finally{
    model.close()
    await removeTestModel()
    page.off('request',capture)
    page.off('dialog',dialog)
  }
}
