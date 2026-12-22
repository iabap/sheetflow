import test from 'node:test'
import assert from 'node:assert/strict'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {createServer} from 'node:http'
import {createInterface} from 'node:readline'
import {mkdtemp,rm,writeFile} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'

test('stdio handshake, all tools, multipart files and recoverable errors',{timeout:20000},async t=>{
  const dir=await mkdtemp(join(tmpdir(),'sheetflow-'))
  const csv=join(dir,'data.csv'),xlsx=join(dir,'book.xlsx')
  await writeFile(csv,'customer,amount\nabc,123\n')
  await writeFile(xlsx,Buffer.from([80,75,0,1,2]))
  const requests=[]
  let status=200
  const server=createServer(async (req,res)=>{
    const chunks=[]
    for await(const chunk of req)chunks.push(chunk)
    const data=req.method==='POST'?await new Response(Buffer.concat(chunks),{headers:req.headers}).formData():null
    requests.push({url:req.url,auth:req.headers.authorization,method:req.method,data})
    res.writeHead(status,{'Content-Type':'application/json'})
    res.end(JSON.stringify(status!==200?{message:'令牌过期'}:req.url.endsWith('sync-draft')?
      {draftId:'id',url:'/#studio?code=DEMO&draft=id'}:{ok:true}))
  })
  server.listen(0,'127.0.0.1')
  await once(server,'listening')
  const base='http://127.0.0.1:'+server.address().port
  const child=spawn(process.execPath,[fileURLToPath(new URL('../sheetflow-mcp.mjs',import.meta.url))],
    {env:{...process.env,SHEETFLOW_URL:base+'/',SHEETFLOW_TOKEN:'sf_pat_test',SHEETFLOW_SUBJECT:'DEMO'}})
  t.after(async()=>{
    child.kill()
    server.close()
    server.closeAllConnections()
    await rm(dir,{recursive:true,force:true})
  })
  const lines=createInterface({input:child.stdout})[Symbol.asyncIterator]()
  let id=0
  async function rpc(method,params){
    child.stdin.write(JSON.stringify({jsonrpc:'2.0',method,id:++id,params})+'\n')
    const reply=JSON.parse((await lines.next()).value)
    assert.equal(reply.jsonrpc,'2.0')
    assert.equal(reply.id,id)
    assert.equal(reply.error,undefined)
    return reply.result
  }
  const tool=(name,args={})=>rpc('tools/call',{name:'sheetflow_'+name,arguments:args})
  const success=async(...args)=>{
    const result=await tool(...args)
    assert.ok(!result.isError,result.content[0].text)
    return JSON.parse(result.content[0].text)
  }
  assert.equal((await rpc('initialize',{protocolVersion:'2024-11-05'})).protocolVersion,'2024-11-05')
  child.stdin.write('{"jsonrpc":"2.0","method":"notifications/initialized"}\n')
  assert.deepEqual(await rpc('ping'),{})
  assert.equal((await rpc('tools/list')).tools.length,12)
  assert.deepEqual(await success('get_schema'),{ok:true})
  await success('inspect_source',{filePath:csv,includeGrid:true,sheetIndex:0,header:1,rowCount:8,startRow:3})
  const source=requests.at(-1).data
  assert.equal(source.get('file').name,'data.csv')
  assert.match(await source.get('file').text(),/abc,123/)
  assert.equal(source.get('includeGrid'),'true')
  assert.equal(source.get('sheetIndex'),'0')
  assert.equal(source.get('startRow'),'3')
  await success('inspect_layout',{filePath:xlsx,code:'OTHER'})
  assert.equal(requests.at(-1).data.get('code'),'OTHER')
  assert.equal(requests.at(-1).data.get('layout').size,5)
  const plan={sources:[{name:'A',header:1},{name:'B',header:1}],steps:[],outputs:[]}
  const files={plan,sourceFiles:[[csv,xlsx],[csv]],layoutFile:xlsx}
  await success('dry_run',{...files,previewIndex:0,preview:'selectedSheet',sheet:'结果',rowLimit:3,validate:true,referenceFile:xlsx})
  const trial=requests.at(-1).data
  assert.equal(trial.get('preview'),'selectedSheet')
  assert.equal(trial.get('sheet'),'结果')
  assert.equal(trial.get('rowLimit'),'3')
  assert.equal(trial.get('validate'),'true')
  assert.equal(trial.get('reference').name,'book.xlsx')
  assert.deepEqual(JSON.parse(trial.get('plan')),plan)
  assert.deepEqual(trial.getAll('source0').map(f=>f.name),['data.csv','book.xlsx'])
  assert.equal(trial.get('source1').name,'data.csv')
  assert.equal(trial.get('previewIndex'),'0')
  await success('analyze_regions',{filePath:xlsx})
  assert.equal(requests.at(-1).url,'/api/mcp/analyze-regions')
  for(const action of ['render_preview','validate_formulas','export_sample','compare_reference']){
    await success(action,{...files,...(action==='compare_reference'?{referenceFile:xlsx}:{})})
    assert.equal(requests.at(-1).url,'/api/mcp/review')
    assert.equal(requests.at(-1).data.get('action'),action)
  }
  const saved=await success('sync_draft',{...files,referenceFile:xlsx,title:'同步',verify:false,retainExisting:true})
  assert.equal(saved.url,base+'/#studio?code=DEMO&draft=id')
  assert.equal(requests.at(-1).data.get('verify'),'false')
  assert.equal(requests.at(-1).data.get('reference').name,'book.xlsx')
  assert.equal(requests.at(-1).data.get('title'),'同步')
  await success('list_templates')
  await success('get_template',{code:'A+B',id:3})
  assert.deepEqual(requests.map(r=>r.url),['schema','inspect-source','inspect-layout','dry-run','analyze-regions','review','review','review','review','sync-draft',
    'templates?code=DEMO','templates/3?code=A%2BB'].map(p=>'/api/mcp/'+p))
  assert.ok(requests.every(r=>r.auth==='Bearer sf_pat_test'))
  for(const filePath of [join(dir,'missing.xlsx'),csv]){
    assert.equal((await tool('inspect_layout',{filePath})).isError,true)
  }
  assert.equal(requests.length,12)
  status=401
  const error=await tool('get_schema')
  assert.equal(error.isError,true)
  assert.match(error.content[0].text,/401.*令牌过期/)
  server.close()
  server.closeAllConnections()
  assert.equal((await tool('get_schema')).isError,true)
  assert.deepEqual(await rpc('ping'),{})
})

test('missing credentials and malformed requests leave the transport usable',{timeout:5000},async()=>{
  const child=spawn(process.execPath,[fileURLToPath(new URL('../sheetflow-mcp.mjs',import.meta.url))],
    {env:{...process.env,SHEETFLOW_TOKEN:''}})
  const lines=createInterface({input:child.stdout})
  child.stdin.end([
    '{',
    JSON.stringify({jsonrpc:'2.0',id:1,method:'unknown'}),
    JSON.stringify({jsonrpc:'2.0',id:2,method:'tools/call',params:{name:'sheetflow_get_schema'}}),
    JSON.stringify({jsonrpc:'2.0',id:3,method:'ping'}),''
  ].join('\n'))
  const responses=[]
  for await(const line of lines)responses.push(JSON.parse(line))
  assert.equal(responses[0].error.code,-32700)
  assert.equal(responses[1].error.code,-32601)
  assert.equal(responses[2].result.isError,true)
  assert.match(responses[2].result.content[0].text,/SHEETFLOW_TOKEN/)
  assert.deepEqual(responses[3].result,{})
})
