import assert from 'node:assert/strict'
import path from 'node:path'
import {readFile} from 'node:fs/promises'

export async function verifyMultiformat(page,evidence,entries){
  const base=new URL(page.url()).origin
  const btn=name=>page.getByRole('button',{name,exact:true})
  const field=name=>page.getByLabel(name,{exact:true})
  const shot=name=>page.screenshot({path:path.join(evidence,name+'.png'),animations:'disabled'})
  const mobile=async name=>{
    await page.setViewportSize({width:390,height:844})
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth),390)
    if(name)await shot(name)
    await page.setViewportSize({width:1440,height:1080})
  }
  const fixtures=path.join(evidence,'..','ui-fixtures')
  const csv=path.join(fixtures,'invoices.csv'),xls=path.join(fixtures,'legacy.xls')
  await page.locator('nav a[href="#studio"]').click()
  await field('批量导入数据文件').setInputFiles([csv,xls])
  await page.getByText('已选 2 / 3 张表').waitFor()
  const rows=page.locator('.mapping .entry')
  assert.match(await rows.nth(0).innerText(),/发票号码/)
  assert.match(await rows.nth(1).innerText(),/商品明细/)
  assert.match(await rows.nth(2).innerText(),/隐藏表/)
  await shot('multiformat-sources')
  await mobile('multiformat-mobile')
  for(const [index,expected] of [[0,'202612345678901234'],[1,'2026-01-02']]){
    await rows.nth(index).getByText('预览数据').click()
    const dialog=page.getByRole('dialog')
    await dialog.getByText(expected,{exact:true}).waitFor()
    await dialog.getByText('001234',{exact:true}).waitFor()
    if(!index)await shot('multiformat-intake')
    await dialog.getByRole('button',{name:'关闭'}).click()
  }
  await btn('手动配置').click()
  await page.getByRole('table',{name:'步骤试算结果'}).getByText('202612345678901234',{exact:true}).waitFor()
  await field('模板名称').fill('多格式核对')
  await btn('运行试算').click()
  await btn('保存模板').click()
  await btn('确认发布 v1').click()
  await btn('去使用模板').waitFor()
  async function exportExcel(runner){
    const accepted=page.waitForResponse(r=>r.url().endsWith('/jobs')&&r.request().method()==='POST')
    const download=page.waitForEvent('download')
    await btn('导出 Excel').click()
    const response=await accepted
    assert.equal(response.status(),202)
    assert.equal((await response.json()).status,'QUEUED')
    const status=page.locator('.flow-job[role=status]')
    await status.getByText('取消任务').waitFor()
    await status.getByText('已完成').waitFor()
    const output=await download
    assert.equal(output.suggestedFilename(),runner?'多格式核对_v1.xlsx':'加工结果.xlsx')
    const data=await readFile(await output.path())
    assert.match(entries(data).get('xl/worksheets/sheet1.xml').toString(),/202612345678901234/)
    assert.match(entries(data).get('xl/worksheets/sheet2.xml').toString(),/001234/)
    const [again]=await Promise.all([page.waitForEvent('download'),status.getByText('重新下载').click()])
    assert.ok(data.equals(await readFile(await again.path())))
    if(!runner)await shot('async-export-progress')
    await mobile()
  }
  await exportExcel(false)
  await btn('去使用模板').click()
  await field('上传 invoices').setInputFiles(csv)
  await field('上传 商品明细').setInputFiles(xls)
  await btn('开始试算并预览').click()
  await page.locator('.runner .paper').getByText('202612345678901234',{exact:true}).waitFor()
  const originalSize=page.viewportSize()
  await page.setViewportSize({width:390,height:844})
  const viewport=page.locator('.runner .book .viewport')
  await page.locator('.runner .book').getByRole('button',{name:'向右查看列'}).click()
  await page.waitForFunction(()=>document.querySelector('.runner .book .viewport')?.scrollLeft>0)
  assert.ok(await viewport.evaluate(el=>el.scrollWidth>el.clientWidth && el.querySelector('td').offsetWidth>=140))
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth),390)
  await page.setViewportSize(originalSize)
  await exportExcel(true)
  // Keep a real batch running while History mounts, then verify its automatic refresh.
  const csrf=await (await page.request.get(base+'/api/csrf')).json()
  const plan={sources:[{name:'分组',sheet:'',header:1}],steps:[],outputs:[{sheet:'结果',input:'分组'}],split:{input:'分组',field:'编号'}}
  const batch=name=>page.request.post(base+'/api/flows/jobs',{
    headers:{[csrf.headerName]:csrf.token},
    multipart:{code:'DEMO',name,plan:JSON.stringify(plan),source0:{name:'分组.csv',mimeType:'text/csv',
      buffer:Buffer.from('编号\n'+Array.from({length:600},(_,i)=>'A'+i).join('\n'))}}
  })
  assert.equal((await batch('分组核对')).status(),202)
  await page.getByText('查看运行记录',{exact:true}).click()
  await page.getByText('进行中的导出任务').waitFor()
  const archived=page.locator('tbody tr').filter({hasText:'多格式核对'})
  await archived.nth(1).waitFor()
  assert.match(await archived.first().innerText(),/模板运行/)
  assert.match(await archived.nth(1).innerText(),/设计台/)
  await page.locator('.active-jobs').getByText(/正在生成第/).waitFor()
  await page.locator('.active-jobs .job-label b').filter({hasText:/^[1-9]\d%$/}).waitFor()
  await shot('history-jobs')
  await mobile()
  await page.locator('tbody tr').filter({hasText:'分组核对'}).waitFor({timeout:45000})
  await page.locator('.active-jobs').waitFor({state:'hidden'})
  const nextSerial=async()=>(await (await page.request.get(base+'/api/serials')).json()).find(r=>r.code==='LETTER_NO').nextPreview
  const before=await nextSerial()
  plan.split.serialRule='LETTER_NO'
  plan.split.pattern='{流水号}_{分组}'
  const queued=await batch('测试取消')
  assert.equal(queued.status(),202)
  const {id}=await queued.json()
  await page.reload()
  await page.locator('.active-jobs').getByText(/正在生成第 [1-9]\d+ /).waitFor()
  const cancelled=page.waitForResponse(r=>r.url().endsWith('/jobs/'+id+'/cancel'))
  await btn('取消任务').click()
  assert.equal((await (await cancelled).json()).status,'CANCELLED')
  await page.locator('.active-jobs').waitFor({state:'hidden'})
  assert.equal(await nextSerial(),before)
  assert.equal(await page.locator('tbody tr').filter({hasText:'测试取消'}).count(),0)
  console.log('PASS History cancellation mid-batch / MySQL serial unchanged')
  console.log('PASS GBK CSV + XLS / Studio and Runner async downloads / History live progress and refresh / 390px')
}
