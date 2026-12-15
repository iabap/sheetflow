// SHEETFLOW_BROWSER_CHANNEL=chrome node tools/isolated.mjs --test --diagnose
import assert from 'node:assert/strict'
import {execFileSync} from 'node:child_process'
import {examples} from '../src/flow.js'
import {mkdir} from 'node:fs/promises'
import path from 'node:path'
import {chromium} from 'playwright-core'

export async function verifyDiagnosis({url,trial,target}){
  assert.match(url,/^http:\/\/127\.0\.0\.1:\d+$/)
  assert.ok(!['18766','13306'].includes(new URL(url).port))
  const evidence=path.join(target,'ui-evidence')
  await mkdir(evidence,{recursive:true})
  const browser=await chromium.launch({channel:process.env.SHEETFLOW_BROWSER_CHANNEL||process.env.XZF_BROWSER_CHANNEL||'chrome'})
  try{
    const desktop={width:1440,height:1580}
    const page=await browser.newPage({viewport:desktop})
    const errors=[]
    page.on('pageerror',e=>errors.push(e.message))
    page.setDefaultTimeout(20000)
    const btn=name=>page.getByRole('button',{name,exact:true})
    const post=async(route,options)=>{
      const csrf=await (await page.request.get(url+'/api/csrf')).json()
      const response=await page.request.post(url+route,{headers:{[csrf.headerName]:csrf.token},...options})
      assert.ok(response.ok(),await response.text())
      return response.json()
    }
    await page.goto(url+'/login')
    await page.locator('[name=username]').fill('trial')
    await page.locator('[name=password]').fill(trial)
    await btn('登录工作台').click()
    await btn('退出').waitFor()
    const source0={name:'销售明细.csv',mimeType:'text/csv',buffer:Buffer.from(
      '编号,名称,发货状态,余额\n310081,青岚商贸,已发,1200\n310081,青岚商贸,待发,300\n310082,海星设备,待发,1680\n120930,北辰实业,已发,940.25\n310084,云溪材料,已发,360\n310085,华远机械,待发,1800\n')}
    const ledger='代码,类别,金额\n310081,正常,1500\n310082,调整,900\n310082,调整,780\n0000120930,正常,940.25\n310085,正常,1300\n'
    const csv=text=>({name:'往来记录.csv',mimeType:'text/csv',buffer:Buffer.from(text)})
    const plan={sources:[{name:'销售明细',header:1},{name:'往来记录',header:1}],
      steps:[{name:'已发货',op:'filter',input:'销售明细',field:'发货状态',fn:'eq',arg:'已发',constant:true},
        {name:'待发货',op:'filter',input:'销售明细',field:'发货状态',fn:'eq',arg:'待发',constant:true},
        {name:'排除调整项',op:'filter',input:'往来记录',field:'类别',fn:'ne',arg:'调整',constant:true},
        {name:'按金额排序',op:'sort',input:'排除调整项',field:'金额',fn:'numDesc'}],
      outputs:[{sheet:'汇总',input:'销售明细'}],
      bindings:[['B2','销售明细','编号','first'],['B3','销售明细','名称','first'],['B6','已发货','余额','sum'],
        ['B8','待发货','余额','sum'],['B10','排除调整项','金额','sum'],['A10','按金额排序','代码','first']]
        .map(([cell,input,field,mode])=>({sheet:'客户对账单',cell,input,field,mode})),
      split:{input:'销售明细',field:'编号',pattern:'{名称}_{分组}_对账单',keys:{排除调整项:'代码',按金额排序:'代码'}}}
    const layout={name:'对账版式.xlsx',mimeType:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      buffer:await (await page.request.get(url+'/api/flows/example?code=DEMO&key=statement')).body()}
    const name='销售余额与往来核对'
    await post('/api/flows/save',{multipart:{name,code:'DEMO',base:'0',plan:JSON.stringify(plan),layout,source0,
      source1:csv(ledger.replace('0000120930','120930'))}})
    // A separate synthetic batch exercises the actual multi-sheet confirmation template.
    const draft={name:'合成底稿.csv',mimeType:'text/csv',buffer:Buffer.from(
      '合成核对样例\n询证函编号,SAP代码,客户名称,合同号,合同金额,收款合计,应收账款余额,已开票金额,车间发货日期\n'+
      'H01,310081,青岚商贸,T01,30000,12000,18000,30000,2026-09-01\n'+
      'H02,310082,海星设备,T02,412350.39,0,412350.39,412350.39,2026-08-11\n'+
      'H03,310083,北辰实业,T03,7600,0,7600,0,\n'+
      'H04,310084,云溪材料,T04,3900,0,3900,0,\n')}
    const records=csv('客户,付款参考,总帐金额,文本,凭证类型,总账科目,凭证日期\n'+
      '310081,T01,18000,销售,RV,1122010020,2026-09-01\n'+
      '310082,T02,412350.39,重分类,SA,1122010020,2026-08-11\n'+
      '310083,T03,7600,销售,RV,1122010020,2026-08-12\n')
    const master={...layout,name:'询证函.xlsx',buffer:await (await page.request.get(url+'/api/flows/example?code=DEMO&key=master')).body()}
    const title='企业往来询证函核对'
    await post('/api/flows/save',{multipart:{name:title,code:'DEMO',base:'0',plan:JSON.stringify(examples.master.plan),
      layout:master,source0:draft,source1:records}})
    const live=(process.env.SHEETFLOW_LIVE_DIAGNOSE??process.env.XZF_LIVE_DIAGNOSE)==='1'
    if(live)await post('/api/models',{data:{name:'本地体检',modelName:'qwen3.6:35b-mlx',provider:'OLLAMA',
      isDefault:true,baseUrl:'http://127.0.0.1:11434'}})
    await page.locator('nav a[href="#run"]').click()
    await page.locator('.market-card').filter({hasText:name}).getByText('开始使用').click()
    await page.getByLabel('上传 销售明细').setInputFiles(source0)
    await page.getByLabel('上传 往来记录').setInputFiles(csv(ledger))
    const diagnosis=page.locator('.diagnosis')
    const diagnose=async button=>{
      const [res]=await Promise.all([page.waitForResponse(r=>r.url().endsWith('/diagnose'),{timeout:135000}),btn(button).click()])
      assert.ok(res.ok())
      return res.json()
    }
    const report=await diagnose('AI 检查数据')
    assert.deepEqual(report.issues.map(i=>i.title),['部分分组没有明细','跨表金额勾稽存在差异'])
    assert.deepEqual(report.issues[0].items.map(i=>i.category),['FILTERED_OUT','KEY_FORMAT','ABSENT_IN_SOURCE'])
    assert.match(report.issues[0].detail,/同时影响下游「按金额排序」/)
    assert.equal(report.overview.matchedGroups,2)
    assert.equal(report.overview.reconciledGroups,1)
    if(live){
      assert.equal(report.aiUsed,true)
      assert.match(report.summary,/11 行，5 组中 2 组完整匹配，1 组金额勾稽一致/)
      assert.match(report.summary,/筛选|格式|原表/)
      assert.notEqual(report.issues[0].suggestion,report.issues[1].suggestion)
      console.log('Ollama',report.modelName,report.summary,...report.issues.map(i=>i.suggestion))
    }
    await diagnosis.locator('.funnel summary').click()
    assert.equal(await diagnosis.locator('.coverage').count(),2)
    const tables=diagnosis.locator('.evidence')
    assert.equal(await tables.nth(0).locator('tbody tr').count(),3)
    assert.equal(await tables.nth(1).locator('tbody tr').count(),4)
    assert.match(await tables.nth(1).innerText(),/差额 \+500.00/)
    await tables.first().locator('summary').click()
    assert.ok(await tables.first().locator('table').isHidden())
    await tables.first().locator('summary').click()
    assert.equal(await diagnosis.locator('.fix-list input:checked').count(),1)
    // Frame the full expanded report below the sticky navigation at the tested width.
    const shot=async (size,prefix='diagnose-rich-')=>{
      const height=await diagnosis.evaluate(el=>Math.ceil(el.getBoundingClientRect().height))
      const nav=await page.locator('.topbar').evaluate(el=>Math.ceil(el.getBoundingClientRect().height))
      await page.setViewportSize({width:page.viewportSize().width,height:height+nav+28})
      await diagnosis.evaluate((el,offset)=>window.scrollBy(0,el.getBoundingClientRect().top-offset),nav+12)
      await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))))
      const box=await diagnosis.boundingBox()
      assert.ok(box.y>=nav&&box.y+box.height<=page.viewportSize().height)
      await page.screenshot({path:path.join(evidence,prefix+size+'.png'),animations:'disabled'})
    }
    await shot('desktop')
    await page.setViewportSize({width:390,height:844})
    const overflow=await page.evaluate(()=>[document.documentElement,...document.querySelectorAll('.diagnosis,.panorama,.funnel,.evidence,.issue')]
      .map(el=>el.scrollWidth-el.clientWidth))
    assert.ok(overflow.every(n=>n===0),JSON.stringify(overflow))
    console.log('Chrome 390px overflow',overflow)
    await shot('mobile')
    await page.setViewportSize(desktop)
    const fixed=await diagnose('应用选中修复并重新试算')
    assert.equal(fixed.overview.matchedGroups,3)
    assert.equal(fixed.overview.reconciledGroups,2)
    assert.equal(fixed.fixes.length,0)
    assert.equal(fixed.issues[0].items.length,2)
    await page.locator('.runtime').getByText(/忽略拆分键前导零与空格/).waitFor()
    await page.locator('.results .paper').waitFor()
    const [download]=await Promise.all([page.waitForEvent('download'),btn('导出 ZIP').click()])
    assert.equal(await download.failure(),null)
    assert.match(download.suggestedFilename(),/\.zip$/)
    await btn('← 返回模板市场').click()
    await page.locator('.market-card').filter({hasText:title}).getByText('开始使用').click()
    await page.getByLabel('上传 导入底稿').setInputFiles(draft)
    await page.getByLabel('上传 FBL5N客户明细账').setInputFiles(records)
    const warning=await diagnose('AI 检查数据')
    assert.equal(warning.status,'WARN')
    await btn('采纳：排除这 2 个无明细分组并重算').waitFor()
    const content=await diagnosis.innerText()
    for(const text of ['按「SAP代码」↔「客户」','应收账款余额','总帐金额','询证函!F10、F12','往来明细!E9','412,350.39','差额 +412,350.39'])
      assert.ok(content.includes(text),text)
    await shot('desktop','diagnose-actions-')
    await page.setViewportSize({width:390,height:844})
    const widths=await page.evaluate(()=>[document.documentElement,...document.querySelectorAll('.diagnosis,.report-actions,.adopt,.issue,.diagnosis button,.evidence-scroll,.evidence td')]
      .map(el=>el.scrollWidth-el.clientWidth))
    assert.ok(widths.every(n=>n===0),JSON.stringify(widths))
    console.log('Chrome 390px actions overflow',widths)
    await shot('mobile','diagnose-actions-')
    await page.setViewportSize(desktop)
    const downloadBy=async button=>{
      const [file]=await Promise.all([page.waitForEvent('download'),btn(button).click()])
      assert.equal(await file.failure(),null)
      return file
    }
    const checklist=await downloadBy('导出核对清单 (.xlsx)')
    assert.equal(checklist.suggestedFilename(),'体检核对清单_'+title+'.xlsx')
    const file=await checklist.path()
    execFileSync('unzip',['-tq',file])
    const xml=entry=>execFileSync('unzip',['-p',file,entry],{encoding:'utf8'})
    assert.match(xml('xl/workbook.xml'),/体检概览.*异常与差异明细/s)
    assert.match(xml('xl/worksheets/sheet2.xml'),/左侧合计.*右侧合计.*差额.*<v>412350\.39<\/v>/s)
    await btn('已知晓，继续试算预览').click()
    await page.locator('.results .paper').waitFor()
    assert.equal(await page.locator('#run-preview option').count(),4)
    assert.ok(await diagnosis.locator('.issue').first().isHidden())
    await btn('展开').click()
    const after=await diagnose('采纳：排除这 2 个无明细分组并重算')
    assert.equal(after.status,'PASS')
    assert.equal(after.overview.groupCount,2)
    await page.locator('.runtime').getByText(/已排除 2 个分组/).waitFor()
    await page.locator('.results .paper').waitFor()
    assert.equal(await page.locator('#run-preview option').count(),2)
    await page.setViewportSize({width:1440,height:1170})
    await page.locator('.runtime').evaluate(el=>window.scrollBy(0,el.getBoundingClientRect().top-86))
    await page.screenshot({path:path.join(evidence,'diagnose-after-adopt.png'),animations:'disabled'})
    const archive=await downloadBy('导出 ZIP')
    const zip=await archive.path()
    execFileSync('unzip',['-tq',zip])
    const entries=execFileSync('unzip',['-Z1',zip],{encoding:'utf8'}).trim().split('\n')
    assert.equal(entries.length,2)
    assert.match(entries[0],/310081/)
    assert.match(entries[1],/310083/)
    await btn('清除清洗规则').click()
    assert.equal(await page.locator('.runtime,.results').count(),0)
    assert.equal((await diagnose('AI 检查数据')).overview.groupCount,4)
    assert.equal((await diagnose('采纳：仅保留勾稽一致的 2 组并重算')).status,'PASS')
    await btn('移除 往来记录.csv').click()
    assert.equal(await page.locator('.runtime,.results,.diagnosis').count(),0)
    console.log('PASS exact fields, full XLSX, WARN acknowledgment, adoption, filtered ZIP, clear and upload reset')
    assert.deepEqual(errors,[])
    console.log('PASS branch coverage, lineage, reconciliation, normalization, trial and ZIP job')
  }catch(error){console.error(error);throw error}finally{await browser.close()}
}
