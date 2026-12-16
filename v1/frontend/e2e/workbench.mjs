import {verifyMultiformat} from './multiformat.mjs'
import {verifyFlow} from './flow.mjs'
import {chromium} from 'playwright-core'
import assert from 'node:assert/strict'
import path from 'node:path'
import {readFile,writeFile,mkdir} from 'node:fs/promises'
import {inflateRawSync} from 'node:zlib'
import {randomUUID} from 'node:crypto'

// Read the central directory of our small, non-ZIP64 test exports, including nested workbooks.
function entries(bytes){
  const result=new Map()
  const end=bytes.lastIndexOf(Buffer.from([80,75,5,6]))
  assert.ok(end>=0)
  let p=bytes.readUInt32LE(end+16)
  for(let i=0;i<bytes.readUInt16LE(end+10);i++){
    assert.equal(bytes.readUInt32LE(p),0x02014b50)
    const n=bytes.readUInt16LE(p+28),name=bytes.toString('utf8',p+46,p+46+n)
    const local=bytes.readUInt32LE(p+42)
    const start=local+30+bytes.readUInt16LE(local+26)+bytes.readUInt16LE(local+28)
    const data=bytes.subarray(start,start+bytes.readUInt32LE(p+20))
    result.set(name,bytes.readUInt16LE(p+10)===8?inflateRawSync(data):data)
    p+=46+n+bytes.readUInt16LE(p+30)+bytes.readUInt16LE(p+32)
  }
  return result
}
const serial=n=>'KDJD-'+new Date().getFullYear()+'-'+String(n).padStart(4,'0')
function checkZip(data,first){
  const files=entries(data)
  assert.equal(files.size,3)
  for(const [name,xlsx] of files){
    const expected=serial(first++)
    assert.ok(name.startsWith(expected+'_'),name)
    const sheets=entries(xlsx)
    const sheet=sheets.get('xl/worksheets/sheet1.xml').toString()
    const index=Number(sheet.match(/<c r="F2"[^>]*><v>([0-9]+)<\/v>/)[1])
    const strings=sheets.get('xl/sharedStrings.xml').toString().match(/<si>.*?<\/si>/gs)
    assert.ok(strings[index].includes('发函编号：'+expected))
  }
}

export async function verify({url,trial,target}){
  if(new URL(url).hostname!=='127.0.0.1'||new URL(url).port==='18766')throw Error('only isolated loopback instances allowed')
  const browser=await chromium.launch({channel:process.env.SHEETFLOW_BROWSER_CHANNEL||process.env.XZF_BROWSER_CHANNEL||'msedge',headless:true})
  const desktop={width:1440,height:1080}
  const ctx=await browser.newContext({acceptDownloads:true,viewport:desktop})
  const page=await ctx.newPage()
  page.setDefaultTimeout(12000)
  const evidence=path.join(target,'ui-evidence')
  await mkdir(evidence,{recursive:true})
  const btn=name=>page.getByRole('button',{name,exact:true})
  const nav=key=>page.locator('nav a[href="#'+key+'"]').click()
  const field=name=>page.getByLabel(name,{exact:true})
  const shot=name=>page.screenshot({path:path.join(evidence,name+'.png'),animations:'disabled'})
  const messages=[]
  page.on('pageerror',e=>messages.push(e.message))
  let discard=true
  page.on('dialog',d=>discard?d.accept():d.dismiss())
  const home=page.getByRole('link',{name:'SheetFlow 返回首页'})
  async function mobile(key){
    await page.setViewportSize({width:390,height:844})
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth),390,key)
    await page.setViewportSize(desktop)
  }
  async function login(username,password,labels){
    await page.locator('[name=username]').fill(username)
    await page.locator('[name=password]').fill(password)
    await btn('登录工作台').click()
    await btn('退出').waitFor()
    assert.deepEqual((await page.locator('nav a').allInnerTexts()).map(x=>x.trim()),labels)
    assert.doesNotMatch(await page.locator('.topbar').innerText(),/询证函批次|询证函设置/)
  }
  const operatorPassword=randomUUID()
  let phase='login'
  try{
    await page.goto(url+'/login')
    assert.equal(await page.title(),'登录 · SheetFlow')
    await shot('login')
    await login('trial',trial,['Excel 合成','使用模板','运行记录','系统设置'])
    await btn('进入工作台').waitFor()
    await mobile('studio')
    const frame=async()=>page.locator('.shell').evaluate(el=>{
      const {left,top,width,height}=el.getBoundingClientRect()
      return {left,top,width,height}
    })
    const initialFrame=await frame()
    await field('处理要求').fill('保留首页输入')
    await home.click()
    assert.equal(await field('处理要求').inputValue(),'保留首页输入')
    await field('处理要求').fill('')
    await field('打开模板').selectOption('blank')
    await field('模板名称').fill('未保存草稿')
    discard=false
    await home.click()
    assert.equal(await field('模板名称').inputValue(),'未保存草稿')
    discard=true
    await home.press('Enter')
    await btn('进入工作台').waitFor()
    for(const [route,title] of [['run','模板市场'],['history','运行记录'],['settings','系统设置']]){
      await nav(route)
      await page.getByRole('heading',{name:title,exact:true}).waitFor()
      assert.deepEqual(await frame(),initialFrame)
      await home.click()
      await btn('进入工作台').waitFor()
    }
    console.log('PASS shared frame / home link / draft confirmation / keyboard return')
    phase='settings'
    await nav('settings')
    await btn('＋ 新增模型').click()
    await btn('DeepSeek').click()
    const key='synthetic-'+randomUUID()
    await field('API Key').fill(key)
    await btn('保存').click()
    const model=page.locator('article').filter({hasText:'DeepSeek'})
    await model.getByText(/已配置 Key/).waitFor()
    await model.getByText('编辑').click()
    assert.equal(await field('API Key').inputValue(),'')
    await field('显示名称').fill('DeepSeek · 数据助手')
    await btn('保存').click()
    await model.getByText('DeepSeek · 数据助手').waitFor()
    const models=await (await page.request.get(url+'/api/models?all=true')).json()
    assert.ok(!JSON.stringify(models).includes(key)&&models.some(m=>m.hasApiKey&&m.apiKeyMask))
    await shot('settings-models')
    await btn('流水号规则').click()
    await btn('＋ 新增流水号规则').click()
    await field('规则编码').fill('ORDER_NO')
    await field('规则名称').fill('订单编号')
    await field('前缀').fill('ORD')
    await field('起始号').fill('100')
    await page.getByLabel('日期格式').selectOption('YYYYMM')
    await page.getByLabel('重置周期').selectOption('MONTHLY')
    await page.locator('.sample code').filter({hasText:/ORD-\d{6}-0100/}).waitFor()
    await btn('保存').click()
    await page.locator('article code').filter({hasText:/ORD-\d{6}-0100/}).waitFor()
    await shot('settings-serials')
    await btn('用户管理').click()
    await btn('＋ 新建用户').click()
    await field('用户名').fill('operator')
    await field('显示姓名').fill('模板使用员')
    await page.getByLabel('角色').selectOption('OPERATOR')
    await field('初始密码').fill(operatorPassword)
    await btn('保存').click()
    await page.getByRole('cell',{name:'operator'}).waitFor()
    await shot('settings-users')
    await mobile('settings')
    console.log('PASS login / 4 tabs / masked model edit / serial preview / operator creation')
    phase='studio and runner'
    const {studioPath,zipPath}=await verifyFlow(page,evidence)
    const studio=await readFile(studioPath),runner=await readFile(zipPath)
    checkZip(studio,1);checkZip(runner,4)
    phase='history'
    await nav('history')
    const rows=page.locator('tbody tr').filter({hasText:'企业往来询证函'})
    for(const [first,original] of [[1,studio],[4,runner]]){
      const range=serial(first)+' ~ '+serial(first+2)
      const row=rows.filter({hasText:range})
      await row.waitFor()
      assert.match(await row.innerText(),/管理员/)
      await row.getByText('详情').click()
      const dialog=page.getByRole('dialog')
      assert.match(await dialog.innerText(),/导入底稿.xlsx/)
      assert.match(await dialog.innerText(),/FBL5N客户明细账.xlsx/)
      await btn('关闭').click()
      const [download]=await Promise.all([page.waitForEvent('download'),row.getByText('下载').click()])
      assert.ok(original.equals(await readFile(await download.path())))
    }
    await shot('run-history')
    await mobile('history')
    await field('搜索记录').fill(serial(4))
    await btn('刷新').click()
    await page.waitForFunction(()=>document.querySelectorAll('tbody tr').length===1)
    console.log('PASS 6 sequential serials in filenames and workbooks / byte-identical archived downloads')
    phase='private template'
    await nav('studio')
    await page.getByLabel('打开模板').selectOption('stock')
    await field('模板名称').fill('内部库存')
    await btn('保存模板').click()
    await field('模板可见范围').selectOption('PRIVATE')
    await btn('确认发布 v1').click()
    await btn('去使用模板').waitFor()
    await btn('去使用模板').click()
    await page.getByRole('heading',{name:'内部库存'}).waitFor()
    assert.match(await page.locator('.runner header').innerText(),/仅自己/)
    await btn('← 返回模板市场').click()
    await page.locator('.market-card').filter({hasText:'内部库存'}).waitFor()
    assert.equal(await page.locator('.market-card').count(),4)
    await shot('market')
    await btn('仅自己').click()
    assert.equal(await page.locator('.market-card').count(),1)
    assert.match(await page.locator('.market-card').innerText(),/内部库存/)
    phase='multi-format intake and asynchronous exports'
    await verifyMultiformat(page,evidence,entries)
    phase='operator'
    await btn('退出').click()
    await page.waitForURL(url+'/login')
    await login('operator',operatorPassword,['使用模板','运行记录','系统设置'])
    await page.locator('.market-grid').waitFor()
    await mobile('market')
    assert.equal(await btn('＋ 设计新模板').count(),0)
    assert.doesNotMatch(await page.locator('.market-grid').innerText(),/内部库存/)
    await shot('market-operator')
    await btn('开始使用').first().click()
    await btn('开始试算并预览').waitFor()
    await mobile('run')
    assert.equal(await btn('在设计台编辑').count(),0)
    await home.click()
    await page.locator('.market-grid').waitFor()
    await nav('history')
    await page.getByText('暂无符合条件的导出记录').waitFor()
    assert.equal(await page.locator('tbody tr').count(),0)
    await nav('settings')
    await field('当前密码').waitFor()
    assert.deepEqual(await page.locator('aside button').allInnerTexts(),['个人账号'])
    assert.equal((await page.request.get(url+'/api/users')).status(),403)
    assert.deepEqual(messages,[])
    await writeFile(path.join(evidence,'result.json'),JSON.stringify({browser:browser.version(),serials:6,identicalDownloads:2,mobileWidth:390,pageErrors:messages},null,2))
    console.log('PASS operator login / restricted tabs and history / mobile width on all routes')
  }catch(e){
    console.error('UI stage:',phase,(await page.locator('body').innerText()).slice(0,700))
    throw e
  }finally{await browser.close()}
}
