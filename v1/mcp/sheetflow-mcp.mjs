#!/usr/bin/env node
import {readFile, stat} from 'node:fs/promises'
import {basename, extname} from 'node:path'
import {createInterface} from 'node:readline'

const base = (process.env.SHEETFLOW_URL || 'http://127.0.0.1:8080').replace(/\/+$/, '')
const token = process.env.SHEETFLOW_TOKEN?.trim()
const text = {type:'string'}
const bool = {type:'boolean'}
const integer = minimum => ({type:'integer',minimum})
const code = {...text,description:'主体编码，省略时使用 SHEETFLOW_SUBJECT'}
const inputs = {
  code, plan:{type:'object',description:'完整方案或 {baseRef:上次 planRef,patch:可选修改列表}'},
  sourceFiles:{type:'array',maxItems:16,items:{type:'array',items:text},description:'本地文件路径，按 sources 顺序分组，每组可包含多份文件'},
  layoutFile:text
}
function tool(name,description,properties={},required=[]){
  return {name:'sheetflow_'+name,description,inputSchema:{type:'object',properties,required,additionalProperties:false}}
}
const tools = [
  tool('get_schema','读取可发布主体、限制、方案结构、操作和示例'),
  tool('inspect_source','上传本地 xlsx、xls 或 csv，读取表头和样本。includeGrid 额外返回首个选中工作表的行和合并区域',
    {code,filePath:text,sheetIndex:integer(0),header:{...integer(1),maximum:100},includeGrid:bool,
      startRow:{...integer(1),maximum:50},rowCount:{...integer(1),maximum:25}},['filePath']),
  tool('inspect_layout','上传并检查本地 xlsx 版式',{code,filePath:text},['filePath']),
  tool('analyze_regions','识别候选明细区、小计、合计和可疑公式',{code,filePath:text},['filePath']),
  tool('render_preview','真实渲染一份样本，返回前 100 行',{...inputs,previewIndex:integer(0)},['plan']),
  tool('validate_formulas','重算样本，检查错误与简单合计漏算风险',{...inputs,previewIndex:integer(0)},['plan']),
  tool('compare_reference','与单份历史 xlsx 逐格比较缓存值，返回前 100 处差异',{...inputs,previewIndex:integer(0),referenceFile:text},['plan','referenceFile']),
  tool('export_sample','导出一份样本 xlsx 的 base64，最多 2 MiB，不占正式流水号',{...inputs,previewIndex:integer(0)},['plan']),
  tool('dry_run','推荐 preview=none 精简试算，selectedSheet 需 sheet。validate 同时检查公式，referenceFile 同时比对。返回 planRef 和命名问题 namingIssues，不保存草稿',
    {...inputs,previewIndex:integer(0),preview:{type:'string',enum:['none','selectedSheet','full']},
      sheet:text,rowLimit:{...integer(1),maximum:100},validate:bool,referenceFile:text},['plan']),
  tool('sync_draft','新建或更新个人草稿，先修正 namingIssues，使用中文业务名并更新引用。默认保留未替换的文件并在有数据时试算。返回 Studio 链接',
    {...inputs,title:{...text,minLength:1,maxLength:80},description:{...text,maxLength:400},draftId:text,referenceFile:text,
      visibility:{enum:['SHARED','RESTRICTED','PRIVATE'],type:'string'},verify:bool,retainExisting:bool},['title','plan']),
  tool('list_templates','列出主体下可见的未归档模板',{code}),
  tool('get_template','读取模板版本及方案',{code,id:integer(1)},['id'])
]

async function api(path,body){
  const response = await fetch(base+'/api/mcp/'+path,{
    method:body?'POST':'GET',headers:{Authorization:'Bearer '+token},body,redirect:'error',
    signal:AbortSignal.timeout(180000)
  })
  const data = await response.json().catch(()=>null)
  if(!response.ok)throw Error('HTTP '+response.status+' '+(data?.message || data?.error || response.statusText))
  if(data===null)throw Error('SheetFlow 未返回 JSON，请检查 SHEETFLOW_URL')
  return data
}
const MB=1024*1024
async function attach(form,key,path,kind){
  const ext=typeof path==='string' && extname(path).toLowerCase()
  const allowed=kind==='source'?['.xlsx','.xls','.csv']:kind==='layout'?['.xlsx']:['.xlsx','.zip']
  if(!allowed.includes(ext))throw Error(key+' 文件格式须为 '+allowed.join(' / '))
  const info=await stat(path)
  const max=kind==='layout'?5:kind==='reference'&&ext==='.xlsx'?20:50
  if(!info.isFile()||!info.size||info.size>max*MB)throw Error(key+' 需要非空文件，最多 '+max+' MB')
  form.append(key,new Blob([await readFile(path)]),basename(path))
  return info.size
}
async function call(name,args){
  if(!token)throw Error('请设置 SHEETFLOW_TOKEN')
  const spec=tools.find(t=>t.name===name)
  if(!spec)throw Error('未知工具 '+name)
  for(const field of spec.inputSchema.required)if(args[field]==null)throw Error('缺少 '+field)
  if(name==='sheetflow_get_schema')return api('schema')
  const subject=(args.code || process.env.SHEETFLOW_SUBJECT)?.trim()
  if(!subject)throw Error('请提供 code 或设置 SHEETFLOW_SUBJECT')
  const query='?'+new URLSearchParams({code:subject})
  if(name==='sheetflow_list_templates')return api('templates'+query)
  if(name==='sheetflow_get_template'){
    if(!Number.isSafeInteger(args.id)||args.id<1)throw Error('模板 id 无效')
    return api('templates/'+args.id+query)
  }
  const form=new FormData()
  form.set('code',subject)
  for(const key of Object.keys(spec.inputSchema.properties)){
    if(['code','plan','filePath','sourceFiles','layoutFile','referenceFile'].includes(key))continue
    if(args[key]!=null)form.set(key,String(args[key]))
  }
  if(name==='sheetflow_inspect_source'){
    await attach(form,'file',args.filePath,'source')
    return api('inspect-source',form)
  }
  if(name==='sheetflow_inspect_layout'||name==='sheetflow_analyze_regions'){
    await attach(form,'layout',args.filePath,'layout')
    return api(name==='sheetflow_analyze_regions'?'analyze-regions':'inspect-layout',form)
  }
  form.set('plan',JSON.stringify(args.plan))
  const groups=args.sourceFiles??[]
  if(!Array.isArray(groups)||groups.length>16||!groups.every(Array.isArray))throw Error('sourceFiles 须为最多 16 组路径数组')
  let bytes=0,count=0
  for(const [i,group] of groups.entries())for(const path of group){
    if(++count>64)throw Error('源文件最多 64 份')
    bytes+=await attach(form,'source'+i,path,'source')
    if(bytes>100*MB)throw Error('源文件合计最多 100 MB')
  }
  if(args.layoutFile)await attach(form,'layout',args.layoutFile,'layout')
  if(args.referenceFile)await attach(form,'reference',args.referenceFile,'reference')
  if(name==='sheetflow_dry_run')return api('dry-run',form)
  if(name!=='sheetflow_sync_draft'){
    form.set('action',name.slice('sheetflow_'.length))
    return api('review',form)
  }
  const saved=await api('sync-draft',form)
  if(saved.url)saved.url=base+saved.url
  return saved
}

async function dispatch({method,params}){
  switch(method){
    case 'initialize': {
      const versions=['2025-11-25','2025-06-18','2025-03-26','2024-11-05']
      return {result:{protocolVersion:versions.includes(params?.protocolVersion)?params.protocolVersion:versions[0],
        capabilities:{tools:{}},serverInfo:{name:'sheetflow-mcp',version:'1.0.0'}}}
    }
    case 'ping': return {result:{}}
    case 'tools/list': return {result:{tools}}
    case 'tools/call':
      try{
        const data=await call(params?.name,params?.arguments??{})
        return {result:{content:[{type:'text',text:JSON.stringify(data)}]}}
      }catch(error){
        return {result:{content:[{type:'text',text:error.message || '调用失败'}],isError:true}}
      }
    default: return {error:{code:-32601,message:'Method not found'}}
  }
}
function reply(id,payload){
  process.stdout.write(JSON.stringify({jsonrpc:'2.0',id,...payload})+'\n')
}
for await(const line of createInterface({input:process.stdin,crlfDelay:Infinity})){
  if(!line.trim())continue
  let message
  try{message=JSON.parse(line)}
  catch{reply(null,{error:{code:-32700,message:'Parse error'}});continue}
  if(message?.jsonrpc!=='2.0'||typeof message.method!=='string'){
    reply(null,{error:{code:-32600,message:'Invalid Request'}})
    continue
  }
  // Notifications (including notifications/initialized) have no response or tool side effects.
  if(!Object.hasOwn(message,'id'))continue
  reply(message.id,await dispatch(message))
}
