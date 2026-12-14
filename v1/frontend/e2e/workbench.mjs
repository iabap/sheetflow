import {verifyFlow,verifyHandoff} from './flow.mjs'
// Browser regression against the disposable real server created by tools/isolated.mjs.
import {chromium} from 'playwright-core'
import assert from 'node:assert/strict'
import path from 'node:path'
import {readFile,writeFile,mkdir} from 'node:fs/promises'
export async function verify({url,trial,target,dir}){
 if(new URL(url).hostname!=='127.0.0.1'||new URL(url).port==='18766')throw Error('only isolated loopback instances allowed')
 const browser=await chromium.launch({channel:process.env.XZF_BROWSER_CHANNEL||'msedge',headless:true}),ctx=await browser.newContext({acceptDownloads:true,viewport:{width:1440,height:1080}}),page=await ctx.newPage();page.setDefaultTimeout(12000)
 const evidence=path.join(target,'ui-evidence');await mkdir(evidence,{recursive:true});const fixture=k=>path.join(target,'ui-fixtures',k+'.xlsx'),btn=name=>page.getByRole('button',{name,exact:true}),messages=[];page.on('pageerror',e=>messages.push(e.message));page.on('dialog',d=>d.accept());let phase='login';let count=0
 async function download(name,file){let [d]=await Promise.all([page.waitForEvent('download'),btn(name).click()]);let p=path.join(dir,file);await d.saveAs(p);assert.equal((await readFile(p)).subarray(0,2).toString(),'PK');return p}
 try{
 await page.goto(url+'/login');await page.locator('[name=password]').fill(trial);await btn('登录工作台').click();phase='studio';await verifyFlow(page,evidence);await page.locator('a[href="#settings"]').click();await page.getByRole('heading',{name:'Excel 模板'}).waitFor();phase='settings'
 assert.equal(await page.getByText(/JXLS|协议|兼容旧版/).count(),0)
 assert.equal(await page.locator('.review input[type=file]').count(),1)
 await page.getByRole('table',{name:'询证函'}).waitFor()
 assert.equal(await page.locator('.scope').count(),0)
 await btn('试算预览').click()
 await btn('用内置示例试算').click()
 await page.locator('.trial').getByRole('table',{name:'询证函'}).waitFor()
 await page.getByText(/匹配流水 4 笔，净额 130.00 元/).waitFor()
 await page.locator('.sources summary').click()
 assert.equal(await page.locator('.sources tbody tr').count(),6)
 await btn('设备报表').click()
 assert.equal(await page.locator('.trial .paper tr').nth(7).locator('td').nth(5).innerText(),'80.00')
 await btn('模板与主体').click()
 await btn('设备报表').click()
 await page.getByRole('cell',{name:'143,000.50',exact:true}).waitFor()
 await btn('在线标注').click()
 await page.getByText('设备报表 · A8',{exact:true}).waitFor()
 assert.equal(await page.getByLabel('区域设置').inputValue(),'equipment')
 await page.getByRole('button',{name:/^F8 /}).click()
 assert.match(await page.locator('.trace').innerText(),/底稿.*已开票金额.*最大值/)
 await btn('查看加工规则').click()
 await page.getByLabel('同合同的开票金额').selectOption({index:1})
 await page.screenshot({path:path.join(evidence,'processing.png')})
 await btn('去试算').click()
 assert.equal(await page.locator('.trial .paper').count(),0)
 await btn('用内置示例试算').click()
 await btn('设备报表').click()
 assert.equal(await page.locator('.trial .paper tr').nth(7).locator('td').nth(5).innerText(),'160.00')
 await btn('加工规则').click()
 await page.getByLabel('付款参考为空时').selectOption({index:1})
 await page.getByLabel('匹配后的流水').selectOption({index:1})
 await btn('去试算').click()
 await btn('用内置示例试算').click()
 await page.getByText(/匹配流水 3 笔，净额 -30.00 元/).waitFor()
 await btn('往来明细').click()
 await page.locator('.trial').getByRole('cell',{name:'冲回调整',exact:true}).waitFor()
 await btn('加工规则').click()
 await page.getByLabel('付款参考为空时').selectOption({index:0})
 await page.getByLabel('匹配后的流水').selectOption({index:0})
 await btn('模板与主体').click()
 assert.match(await page.locator('.trace').innerText(),/逐行相加/)
 await btn('往来明细').click()
 await page.getByText('往来明细 · A8',{exact:true}).waitFor()
 assert.equal(await page.getByLabel('区域设置').inputValue(),'postings')
 await btn('询证函').click()
 await page.getByRole('button',{name:/^A5 /}).click()
 await page.getByLabel('单元格内容').fill('地址：合成测试地址')
 await page.getByRole('button',{name:/^F3 /}).click()
 await page.getByLabel('填入字段').selectOption('letter.batchNo')
 assert.equal(await btn('发布新版本').isDisabled(),true)
 await btn('应用标注').click()
 await page.getByText('字段校验通过',{exact:true}).waitFor()
 await btn('填充样张').click()
 await page.getByText('地址：合成测试地址',{exact:true}).waitFor()
 await page.getByText(/客户编码：DEMO-20261031-01/).waitFor()
 await download('下载当前模板','edited.xlsx')
 await btn('移除').click()
 await page.getByRole('table',{name:'询证函'}).waitFor()
 await btn('往来明细').click()
 await page.getByRole('table',{name:'往来明细'}).waitFor()
 const standard=await download('下载标准模板','standard.xlsx');const [chooser]=await Promise.all([page.waitForEvent('filechooser'),btn('上传模板').click()])
 await chooser.setFiles(fixture('invalid'));await page.getByText(/函面!A2：未知/).waitFor();assert.equal(await btn('发布新版本').isDisabled(),true)
 await btn('移除').click()
 const files=await page.evaluateHandle(bytes=>{
   const dt=new DataTransfer()
   dt.items.add(new File([new Uint8Array(bytes)],'模板.xlsx'))
   return dt
 },[...await readFile(standard)])
 await page.locator('.review').dispatchEvent('dragover',{dataTransfer:files})
 await page.locator('.review.dragging').waitFor()
 await page.locator('.review').dispatchEvent('drop',{dataTransfer:files})
 await files.dispose()
 await page.getByText('字段校验通过',{exact:true}).waitFor();for(const n of [0,1,3]){await page.getByRole('combobox',{name:'样张明细行数'}).click();await page.getByRole('option',{name:String(n),exact:true}).click();await btn('设备报表').click();await page.waitForFunction(n=>document.querySelectorAll('.paper tbody tr').length===8+n,n);await download('下载预览样张 (.xlsx)',`preview-${n}.xlsx`)}
 await btn('两份源表').click();let inputs=page.getByLabel('选择或拖入合成样本');for(const [i,k] of ['ar','ledger'].entries()){await Promise.all([page.waitForResponse(r=>r.url().endsWith('/sample-headers')&&r.status()===200),inputs.nth(i).setInputFiles(fixture(k))])}
 await btn('试算预览').click()
 await btn('用样本试算').click()
 await page.locator('.trial').getByRole('table',{name:'询证函'}).waitFor()
 await btn('设备报表').click()
 await page.locator('.trial').getByRole('cell',{name:'500.00',exact:true}).first().waitFor()
 await page.screenshot({path:path.join(evidence,'trial.png')})
 await btn('发布新版本').click();await page.getByText('已发布 v2。',{exact:true}).waitFor();await btn('模板与主体').click();await page.getByText('在线预览 · 当前模板').waitFor();assert.equal(await page.getByText(/JXLS|协议|兼容旧版/).count(),0);await page.getByRole('table',{name:'询证函'}).waitFor();await download('下载预览样张 (.xlsx)','published.xlsx');await page.screenshot({path:path.join(evidence,'settings.png')});console.log('PASS standard / reject invalid / preview 0,1,3 / map samples / publish JXLS v2')
 await page.locator('a[href="#new"]').click();await page.locator('input[type=date]').fill('2026-10-31');let normalNumber,normalZip;
 for(const [tag,ar,ledger,eligible,total] of [['正常','ar','ledger',2,2],['余额不平','mismatch','ledger',1,2],['混客户','mixed','ledger',0,1],['缺参考','ar','missing',2,2],['临时纠偏','rename','ledger',2,2]]){
 phase=tag;await page.getByPlaceholder('如：10 月合成底稿初版').fill('浏览器-'+tag);await page.getByLabel('选择底稿',{exact:true}).setInputFiles([fixture(ledger),fixture(ar)]);await page.waitForFunction(([a,l])=>{const t=[...document.querySelectorAll('.file-slot p')].map(x=>x.textContent);return t[0]?.includes(a+'.xlsx')&&t[1]?.includes(l+'.xlsx')},[ar,ledger]);if(tag==='临时纠偏'){await page.locator('details label').filter({hasText:'应收余额'}).locator('select').selectOption('合成布局余额')}
 const [res]=await Promise.all([page.waitForResponse(r=>new URL(r.url()).pathname==='/api/batches'&&r.request().method()==='POST'),btn('上传并执行预检').click()]);assert.equal(res.status(),201);const b=await res.json();assert.equal(b.eligibleCount,eligible);assert.equal(b.letterCount,total);await page.getByRole('heading',{name:'预检结果'}).waitFor();assert.equal(b.version,2);assert.match(b.businessNo,/^DEMO-\d{8}-\d+$/)
 if(tag==='正常'){assert.equal(b.report.letters[0].processing.sumInvoices,true);normalNumber=b.businessNo;await btn('生成全部 2 封内测函').click();normalZip=await readFile(await download('下载内测 ZIP','normal.zip'));await download('单独下载台账','register.xlsx')}
 if(tag==='余额不平'){assert.equal(b.report.contractDifference,'10.00');await download('导出异常明细','issues.xlsx');await page.screenshot({path:path.join(evidence,'blocked.png')});await btn('仅生成已通过的 1 封').click();await btn('下载内测 ZIP').waitFor()}
 if(tag==='混客户')assert.equal(await btn('仅生成已通过的 0 封').isDisabled(),true)
 if(tag==='缺参考'){assert.ok(b.report.issues.some(i=>i.message.includes('付款参考')&&i.row===3));await page.getByRole('button',{name:/^告警 \(/}).click()}
 console.log('PASS '+tag+' : '+eligible+'/'+total);count++
 }
 phase='history';await page.locator('a[href="#history"]').click();await page.getByPlaceholder('业务批次号或备注').fill(normalNumber);await btn('查询').click();await page.getByText(normalNumber,{exact:true}).waitFor();await page.waitForFunction(()=>document.querySelectorAll('.el-table__body tbody tr').length===1);const zip2=await readFile(await download('ZIP','history.zip'));assert.equal(normalZip.equals(zip2),true);await page.getByRole('button',{name:/查看批次/}).click();await page.getByText(/本批次锁定方案 v2/).waitFor();await page.screenshot({path:path.join(evidence,'history.png')});assert.deepEqual(messages,[]);console.log('PASS filtered history / locked v2 / byte-identical ZIP');await writeFile(path.join(evidence,'result.json'),JSON.stringify({browser:browser.version(),cases:count,historicalZipIdentical:true,templateMode:'JXLS_3',pageErrors:messages},null,2))
 phase='handoff';await verifyHandoff(page);assert.deepEqual(messages,[])
 }catch(e){console.error('UI stage:',phase);throw e}finally{await browser.close()}
}
