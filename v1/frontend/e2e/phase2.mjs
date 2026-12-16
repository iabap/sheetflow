import assert from 'node:assert/strict'
import {createServer} from 'node:http'
import {once} from 'node:events'
import {execFileSync} from 'node:child_process'
import {mkdir} from 'node:fs/promises'
import {chromium} from 'playwright-core'

const url=process.env.SHEETFLOW_TEST_URL||process.env.XZF_TEST_URL
assert.match(url,/^http:\/\/127\.0\.0\.1:\d+$/)
assert.notEqual(new URL(url).port,'18766')
const evidence='../backend/target/ui-evidence'
await mkdir(evidence,{recursive:true})
const desktop={width:1440,height:1080}
const browser=await chromium.launch({channel:process.env.SHEETFLOW_BROWSER_CHANNEL||process.env.XZF_BROWSER_CHANNEL||'chrome',headless:true})
const page=await browser.newPage({viewport:desktop,acceptDownloads:true})
const errors=[],requests=[],prompts=[]
page.setDefaultTimeout(12000)
page.on('dialog',d=>d.accept())
page.on('pageerror',e=>{errors.push(e.message);console.error(e)})
page.on('request',r=>{if(r.url().includes('/api/flows/agent?'))requests.push(r.postDataJSON())})
const btn=name=>page.getByRole('button',{name,exact:true})
const shot=name=>page.screenshot({path:evidence+'/'+name+'.png',animations:'disabled'})
const center=locator=>locator.evaluate(el=>el.scrollIntoView({block:'center'}))
const mobile=async (selector,name)=>{
  await page.setViewportSize({width:390,height:844})
  await center(page.locator(selector))
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-window.innerWidth),0)
  assert.equal(await page.locator(selector).evaluate(el=>el.scrollWidth-el.clientWidth),0)
  await shot(name)
  await page.setViewportSize(desktop)
}
const post=async (path,options)=>{
  const csrf=await (await page.request.get(url+'/api/csrf')).json()
  const response=await page.request.post(url+path,{headers:{[csrf.headerName]:csrf.token},...options})
  assert.ok(response.ok(),await response.text())
  return response.json()
}
const model=createServer(async(req,res)=>{
  let bytes=''
  for await(const chunk of req)bytes+=chunk
  const messages=JSON.parse(bytes).messages
  const prompt=messages.at(-1).content
  let reply={}
  if(messages[0].content.includes('体检助手')){
    const {status,findings}=JSON.parse(prompt)
    assert.doesNotMatch(prompt,/C001|1200|收款明细|客户编码|本期收款/)
    reply={status,summary:status==='PASS'?'表头和金额格式均已通过检查，汇总结果可预览。':'请核对表头行、列名映射和金额格式。',
      issues:findings.map(({severity,type})=>({severity,title:type,location:'数据源 1',detail:type,suggestion:'请核对本次运行的清洗规则。'}))}
  }else{
    prompts.push(prompt)
    const fixed=prompts.length===2
    reply={mode:'propose',message:fixed?'建议按客户编号汇总订单金额，保留现有核对结果。':'初次方案',
      understood:['按客户编号汇总订单金额'],steps:[{op:'group',name:'客户合计',input:'订单',
      keys:[fixed?'客户编号':'客户编码'],metrics:[{field:'订单金额',fn:'sum',as:'合计金额'}]}],
      outputs:[{sheet:'客户汇总',input:'客户合计',columns:[]}]}
    await new Promise(done=>setTimeout(done,prompts.length===1?1500:500))
  }
  res.setHeader('Content-Type','application/json')
  res.end(JSON.stringify({message:{content:JSON.stringify(reply)}}))
})
model.listen(0,'127.0.0.1')
await once(model,'listening')
try{
  await page.goto(url+'/login')
  await page.locator('[name=username]').fill('trial')
  await page.locator('[name=password]').fill(process.env.SHEETFLOW_TRIAL_PASSWORD||process.env.XZF_TRIAL_PASSWORD)
  await btn('登录工作台').click()
  await btn('退出').waitFor()
  const modelId=(await post('/api/models',{data:{name:'本机测试模型',modelName:'mock',provider:'OLLAMA',
    isDefault:true,baseUrl:'http://127.0.0.1:'+model.address().port}})).id
  const name='客户收款汇总'
  const plan={sources:[{name:'收款明细',header:1}],steps:[{op:'group',name:'客户合计',input:'收款明细',
    keys:['客户编号'],metrics:[{field:'金额',fn:'sum',as:'收款合计'}]}],outputs:[{sheet:'汇总',input:'客户合计',columns:[]}]}
  const csv=text=>({name:'本期收款.csv',mimeType:'text/csv',buffer:Buffer.from(text)})
  const saved=await (await page.request.get(url+'/api/flows?code=DEMO')).json()
  if(!saved.some(t=>t.name===name))await post('/api/flows/save',{multipart:{name,code:'DEMO',base:'0',
    plan:JSON.stringify(plan),source0:csv('客户编号,金额\nC001,1')}})
  await page.locator('nav a[href="#run"]').click()
  await page.locator('.market-card').filter({hasText:name}).getByText('开始使用').click()
  await page.getByLabel('上传 收款明细').setInputFiles(csv('本期收款清单\n客户编码,金额\nC001,"￥1,200.00"\nC001,300.00\nC002,450.25\n'))
  await btn('AI 检查数据').click()
  await page.getByText('可一键修复（3 项）').waitFor()
  assert.equal(await page.locator('.fix-list input:checked').count(),3)
  await center(page.locator('.fix-list'))
  await shot('run-oneclick-fixes')
  await mobile('.fix-list','phase2-mobile')
  await btn('应用选中修复并重新试算').click()
  await page.getByText('体检通过',{exact:true}).waitFor()
  await page.locator('.results .paper').waitFor()
  assert.match((await page.locator('.results .paper').innerText()).replaceAll(',',''),/1500/)
  await center(page.locator('.diagnosis'))
  await shot('run-after-fix')
  const [download]=await Promise.all([page.waitForEvent('download'),btn('导出 Excel').click()])
  const file=evidence+'/phase2-export.xlsx'
  await download.saveAs(file)
  const xml=execFileSync('unzip',['-p',file,'xl/worksheets/sheet1.xml']).toString()
  assert.match(xml,/<v>1500(?:\.0+)?<\/v>/)
  assert.match(xml,/<v>450\.25<\/v>/)
  await btn('清除清洗规则').click()
  assert.equal(await page.locator('.results,.runtime').count(),0)
  console.log('PASS three fixes, 390px overflow 0, trial and exported workbook values')
  await page.locator('nav a[href="#studio"]').click()
  await page.getByLabel('打开模板').selectOption('sales')
  await btn('模板助手').click()
  const composer=page.getByLabel('给模板助手的要求')
  const ask='请新增客户汇总表，按客户编号合计订单金额。'
  await composer.fill(ask)
  await btn('发送要求').click()
  await page.locator('.live').getByText(/模型思考中/).waitFor()
  await page.locator('.live').getByText(/已用时 1s/).waitFor()
  await page.locator('.live').getByText(/自动修正/).waitFor()
  await page.locator('.check b').filter({hasText:'试跑通过'}).waitFor()
  assert.equal(await page.locator('.model-origin').innerText(),'由 mock 生成')
  assert.equal(requests.length,1)
  assert.equal(requests[0].state.modelId,modelId)
  assert.ok(requests[0].state.workspaceId)
  assert.equal(prompts.length,2)
  assert.match(prompts[1],/本地核验发现问题/)
  assert.match(prompts[1],/FIELD_NOT_FOUND/)
  assert.match(prompts[1],/客户编号/)
  assert.doesNotMatch(prompts[1],/示例客户甲|C01|1500|一月订单/)
  assert.equal(await page.locator('.thread>p').count(),2)
  assert.doesNotMatch(await page.locator('.thread').innerText(),/初次方案|failedProposal/)
  const badge=page.getByText('已自动修正并复核 · 查看 2 次试算')
  await badge.click()
  assert.match(await page.locator('details.trace').innerText(),/第 6 个加工步骤引用了不存在的列/)
  await shot('agent-self-healed')
  await mobile('.proposal','phase2-mobile-agent')
  await btn('应用并试算').click()
  await page.locator('.final-view .paper').waitFor()
  await page.locator('.final-view').getByText('客户汇总',{exact:true}).click()
  await page.locator('.final-view .paper').getByText('合计金额',{exact:true}).waitFor()
  await page.reload()
  await page.locator('.thread').getByText(ask,{exact:true}).waitFor()
  assert.equal(await page.locator('.confirmed').count(),0)
  await btn('清空对话').click()
  assert.equal(await page.locator('.thread>p,.confirmed').count(),0)
  assert.equal(await page.evaluate(()=>sessionStorage.getItem('flow-chat:'+JSON.stringify(['trial','DEMO','sales']))),null)
  console.log('PASS live progress, silent repair, mobile overflow 0, apply, refresh and clear')
  await composer.fill(ask)
  await btn('发送要求').click()
  await page.getByText('已试算 2 次 · 查看核验过程').waitFor()
  assert.equal(requests.length,2)
  assert.equal(prompts.length,4)
  assert.match(await page.locator('.check').innerText(),/试跑未通过.*第 6 个加工步骤引用了不存在的列/)
  assert.ok(await btn('应用并试算').isDisabled())
  await btn('重新编辑上次要求').click()
  assert.equal(await composer.inputValue(),ask)
  await btn('← 新建任务').click()
  await btn('进入工作台').waitFor()
  assert.equal(await page.evaluate(()=>sessionStorage.getItem('flow-chat:'+JSON.stringify(['trial','DEMO','sales']))),null)
  assert.deepEqual(errors,[])
  console.log('PASS exhausted retries, draft protected, new task reset')
} catch(error){
  console.error((await page.locator('body').innerText()).slice(-1500))
  await shot('phase2-debug')
  throw error
} finally{
  await browser.close()
  model.close()
}
