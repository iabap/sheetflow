import assert from 'node:assert/strict'
import {mkdir} from 'node:fs/promises'
import path from 'node:path'
import {chromium} from 'playwright-core'

// The isolated launcher supplies a disposable database and can age one synthetic export.
export async function verifyPhase3({url,trial,target,ageRun}){
  assert.match(url,/^http:\/\/127\.0\.0\.1:\d+$/)
  assert.ok(!['18766','13306'].includes(new URL(url).port))
  const evidence=path.join(target,'ui-evidence')
  await mkdir(evidence,{recursive:true})
  const browser=await chromium.launch({channel:process.env.SHEETFLOW_BROWSER_CHANNEL||process.env.XZF_BROWSER_CHANNEL||'chrome',headless:true})
  const desktop={width:1440,height:960}
  const page=await browser.newPage({viewport:desktop})
  page.setDefaultTimeout(10000)
  const errors=[]
  page.on('dialog',d=>d.accept())
  page.on('pageerror',e=>errors.push(e.message))
  const button=name=>page.getByRole('button',{name,exact:true})
  const nav=id=>page.locator('nav a[href="#'+id+'"]').click()
  const shot=name=>page.screenshot({path:path.join(evidence,name+'.png'),animations:'disabled'})
  const mobile=async(selector,filename)=>{
    await page.setViewportSize({width:390,height:844})
    await page.locator(selector).scrollIntoViewIfNeeded()
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0,selector)
    assert.equal(await page.locator(selector).evaluate(el=>el.scrollWidth-el.clientWidth),0,selector)
    if(selector==='.pagination')assert.equal(await page.locator('.table-scroll').evaluate(el=>el.scrollWidth-el.clientWidth),0)
    await shot(filename)
    await page.setViewportSize(desktop)
    await page.evaluate(()=>window.scrollTo(0,0))
  }
  const get=async endpoint=>{
    const res=await page.request.get(url+endpoint)
    assert.ok(res.ok())
    return res.json()
  }
  const post=async(endpoint,multipart)=>{
    const csrf=await get('/api/csrf')
    const res=await page.request.post(url+endpoint,{multipart,headers:{[csrf.headerName]:csrf.token}})
    if(!res.ok())throw Error(await res.text())
    return res
  }
  const csv=n=>({name:'销售明细-'+String(n).padStart(2,'0')+'.csv',mimeType:'text/csv',
    buffer:Buffer.from('区域,金额\n华东,1200\n华南,800\n华东,60\n')})
  const source='销售明细核对',copy='区域销售月报'
  const filter={op:'filter',name:'有效订单',input:'销售明细',field:'金额',fn:'gte',constant:true,arg:'1'}
  const plan={sources:[{name:'销售明细',header:1}],steps:[filter,{op:'sort',name:'区域排序',input:'有效订单',field:'区域',fn:'asc'}],
    outputs:[{sheet:'销售月报',input:'区域排序',columns:[]}]}
  const card=name=>page.locator('.market-card').filter({hasText:name})
  try{
    await page.goto(url+'/login')
    await page.locator('[name=username]').fill('trial')
    await page.locator('[name=password]').fill(trial)
    await button('登录工作台').click()
    await button('退出').waitFor()
    await post('/api/flows/save',{code:'DEMO',name:source,base:'0',plan:JSON.stringify(plan),source0:csv(1)})
    await nav('run')
    await card(source).getByText('开始使用').click()
    await button('克隆').click()
    await page.getByLabel('新模板名称').fill(copy)
    await page.getByLabel('模板简介').fill('按区域汇总销售明细，生成月度核对表。')
    await button('确认克隆').click()
    await page.getByRole('heading',{name:copy,exact:true}).waitFor()
    const rows=await get('/api/flows?code=DEMO')
    const v1=rows.find(t=>t.name===copy)
    assert.equal(v1.revision,1)
    const upgraded={sources:plan.sources,steps:[{...filter,arg:'100'},{name:'区域汇总',op:'group',input:'有效订单',
      keys:['区域'],metrics:[{field:'金额',fn:'sum',as:'销售额'}]}],outputs:[{sheet:'销售月报',input:'区域汇总',columns:[]}],
      bindings:[{sheet:'示例',cell:'A2',input:'区域汇总',field:'区域',mode:'first'},
        {sheet:'示例',cell:'B2',input:'区域汇总',field:'销售额',mode:'first'}],
      split:{input:'区域汇总',field:'区域',pattern:'{分组}_销售月报'}}
    const layout=await page.request.get(url+'/api/flows/example?code=DEMO&key=stock')
    await post('/api/flows/save',{code:'DEMO',name:copy,base:'1',changeNote:'调整金额门槛，按区域汇总并拆分工作簿',
      plan:JSON.stringify(upgraded),source0:csv(1),layout:{name:'销售月报.xlsx',mimeType:'application/octet-stream',buffer:await layout.body()}})
    await page.reload()
    await card(copy).getByText('开始使用').click()
    await page.getByText('查看历史版本（2 个版本）').click()
    await button('对比上一版').click()
    const dialog=page.getByRole('dialog')
    await dialog.getByText('v1 → v2').waitFor()
    for(const text of ['新增','修改','移除','加工步骤','输出表','模板标注','文件拆分','版式文件','区域排序','区域汇总'])
      assert.ok((await dialog.innerText()).includes(text),text)
    await shot('template-diff-modal')
    await mobile('.comparison','phase3-mobile')
    await button('关闭').click()
    await button('回滚此版').click()
    await page.getByLabel('回滚说明（选填）').fill('恢复初版明细口径')
    await button('确认回滚').click()
    await page.getByText('查看历史版本（3 个版本）').waitFor()
    assert.equal(await page.getByLabel('模板版本').locator('option:checked').innerText(),'v3 (最新)')
    assert.deepEqual(JSON.parse((await get('/api/flows?code=DEMO')).find(t=>t.name===copy&&t.revision===3).definition),JSON.parse(v1.definition))
    await button('归档').click()
    await card(source).waitFor()
    assert.equal(await card(copy).count(),0)
    await button('已归档').click()
    await card(copy).getByText('恢复启用').waitFor()
    assert.equal(await card(source).count(),0)
    await shot('template-archived-market')
    await button('恢复启用').click()
    await card(copy).getByText('开始使用').click()
    await button('删除').click()
    await card(source).waitFor()
    assert.equal(await card(copy).count(),0)
    assert.equal((await get('/api/flows?code=DEMO&includeArchived=true')).length,1)
    console.log('PASS clone / upgrade / structured diff / rollback as v3 / archive / restore / delete / mobile diff overflow 0')
    const templateId=rows.find(t=>t.name===source).id
    for(let i=1;i<=27;i++){
      const res=await post('/api/flows/run/'+templateId+'/export',{code:'DEMO',source0:csv(i)})
      await res.dispose()
    }
    ageRun()
    await card(source).getByText('开始使用').click()
    await button('删除').click()
    await page.getByRole('alert').filter({hasText:/该模板已有导出运行记录/}).waitFor()
    await nav('history')
    await page.getByText('共 27 条导出记录').waitFor()
    assert.ok(await button('上一页').isDisabled())
    await button('下一页').click()
    await page.getByText('第 2 / 2 页 · 共 27 条').waitFor()
    assert.equal(await page.locator('tbody tr').count(),7)
    await button('上一页').click()
    await page.getByText('第 1 / 2 页 · 共 27 条').waitFor()
    const date=offset=>new Date(Date.now()+offset*86400000).toISOString().slice(0,10)
    await page.getByLabel('开始日期').fill(date(-30))
    await page.getByLabel('结束日期').fill(date(1))
    await page.getByText('共 26 条导出记录').waitFor()
    await button('下一页').click()
    await page.getByText('第 2 / 2 页 · 共 26 条').waitFor()
    assert.ok(await button('下一页').isDisabled())
    await page.evaluate(()=>window.scrollTo(0,0))
    await shot('history-paginated')
    await mobile('.pagination','phase3-mobile-history')
    await page.getByLabel('每页条数').selectOption('50')
    await page.getByText('第 1 / 1 页 · 共 26 条').waitFor()
    assert.equal(await page.locator('tbody tr').count(),26)
    console.log('PASS 27 real exports / delete guard / paging / date range / page size / mobile pagination overflow 0')
    await nav('settings')
    await button('存储与清理').click()
    await page.locator('.stats dd').getByText('27',{exact:true}).waitFor()
    await shot('settings-storage')
    await mobile('.storage','phase3-mobile-storage')
    await button('立即清理过期归档').click()
    await page.getByText(/已清理 1 条运行记录/).waitFor()
    await page.locator('.stats dd').getByText('26',{exact:true}).waitFor()
    await button('模型接入').click()
    await button('＋ 新增模型').click()
    await button('OpenAI 兼容').click()
    await page.getByLabel('API Base URL').fill('http://169.254.169.254')
    await button('保存').click()
    await dialog.getByText('禁止访问云元数据或链路本地地址').waitFor()
    assert.deepEqual(errors,[])
    console.log('PASS storage stats / expired archive removed / SSRF rejection / mobile storage overflow 0')
  }catch(e){
    console.error((await page.locator('body').innerText()).slice(-800))
    await shot('phase3-debug')
    throw e
  }finally{await browser.close()}
}
