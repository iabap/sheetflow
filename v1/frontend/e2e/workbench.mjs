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
 await page.goto(url+'/login');await page.locator('[name=password]').fill(trial);await btn('登录工作台').click();await page.locator('a[href="#settings"]').click();await page.getByText('替换母版协议').waitFor();phase='settings';const standard=await download('下载 JXLS 标准母版','standard.xlsx');const upload=page.getByLabel('选择合成母版');await upload.setInputFiles(fixture('invalid'));await page.getByText(/函面!A2：未知/).waitFor();assert.equal(await btn('发布新版本').isDisabled(),true)
 await upload.setInputFiles(standard);await page.getByText('字段校验通过',{exact:true}).waitFor();for(const n of [0,1,3]){await page.getByRole('combobox',{name:'样张明细行数'}).click();await page.getByRole('option',{name:String(n),exact:true}).click();await download('下载预览样张 (.xlsx)',`preview-${n}.xlsx`)}
 await btn('样本表头映射').click();let inputs=page.getByLabel('选择或拖入合成样本');for(const [i,k] of ['ar','ledger'].entries()){await Promise.all([page.waitForResponse(r=>r.url().endsWith('/sample-headers')&&r.status()===200),inputs.nth(i).setInputFiles(fixture(k))])}
 await btn('发布新版本').click();await page.getByText('已发布 v2。',{exact:true}).waitFor();await btn('母版与主体').click();await page.getByText(/当前生效母版：JXLS 3.0 自定义母版/).waitFor();await page.screenshot({path:path.join(evidence,'settings.png')});console.log('PASS standard / reject invalid / preview 0,1,3 / map samples / publish JXLS v2')
 await page.locator('a[href="#new"]').click();await page.locator('input[type=date]').fill('2026-10-31');let normalNumber,normalZip;
 for(const [tag,ar,ledger,eligible,total] of [['正常','ar','ledger',2,2],['余额不平','mismatch','ledger',1,2],['混客户','mixed','ledger',0,1],['缺参考','ar','missing',2,2],['临时纠偏','rename','ledger',2,2]]){
 phase=tag;await page.getByPlaceholder('如：10 月合成底稿初版').fill('浏览器-'+tag);await page.getByLabel('选择底稿',{exact:true}).setInputFiles([fixture(ledger),fixture(ar)]);await page.waitForFunction(([a,l])=>{const t=[...document.querySelectorAll('.file-slot p')].map(x=>x.textContent);return t[0]?.includes(a+'.xlsx')&&t[1]?.includes(l+'.xlsx')},[ar,ledger]);if(tag==='临时纠偏'){await page.locator('details label').filter({hasText:'应收余额'}).locator('select').selectOption('合成布局余额')}
 const [res]=await Promise.all([page.waitForResponse(r=>new URL(r.url()).pathname==='/api/batches'&&r.request().method()==='POST'),btn('上传并执行预检').click()]);assert.equal(res.status(),201);const b=await res.json();assert.equal(b.eligibleCount,eligible);assert.equal(b.letterCount,total);await page.getByRole('heading',{name:'预检结果'}).waitFor();assert.equal(b.version,2);assert.match(b.businessNo,/^DEMO-\d{8}-\d+$/)
 if(tag==='正常'){normalNumber=b.businessNo;await btn('生成全部 2 封内测函').click();normalZip=await readFile(await download('下载内测 ZIP','normal.zip'));await download('单独下载台账','register.xlsx')}
 if(tag==='余额不平'){assert.equal(b.report.contractDifference,'10.00');await download('导出异常明细','issues.xlsx');await page.screenshot({path:path.join(evidence,'blocked.png')});await btn('仅生成已通过的 1 封').click();await btn('下载内测 ZIP').waitFor()}
 if(tag==='混客户')assert.equal(await btn('仅生成已通过的 0 封').isDisabled(),true)
 if(tag==='缺参考'){assert.ok(b.report.issues.some(i=>i.message.includes('付款参考')&&i.row===3));await page.getByRole('button',{name:/^告警 \(/}).click()}
 console.log('PASS '+tag+' : '+eligible+'/'+total);count++
 }
 phase='history';await page.locator('a[href="#history"]').click();await page.getByPlaceholder('业务批次号或备注').fill(normalNumber);await btn('查询').click();await page.getByText(normalNumber,{exact:true}).waitFor();await page.waitForFunction(()=>document.querySelectorAll('.el-table__body tbody tr').length===1);const zip2=await readFile(await download('ZIP','history.zip'));assert.equal(normalZip.equals(zip2),true);await page.getByRole('button',{name:/查看批次/}).click();await page.getByText(/本批次锁定方案 v2/).waitFor();await page.screenshot({path:path.join(evidence,'history.png')});assert.deepEqual(messages,[]);console.log('PASS filtered history / locked v2 / byte-identical ZIP');await writeFile(path.join(evidence,'result.json'),JSON.stringify({browser:browser.version(),cases:count,historicalZipIdentical:true,templateMode:'JXLS_3',pageErrors:messages},null,2))
 }catch(e){console.error('UI stage:',phase);throw e}finally{await browser.close()}
}
