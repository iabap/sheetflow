import test from 'node:test'
import assert from 'node:assert/strict'
import {api} from '../src/api.js'
import {auditActions,hashRoute,mcpConfig} from '../src/platform.js'

test('studio links separate route from safely decoded query',()=>{
  assert.deepEqual(hashRoute('#studio?code=A%2BB&draft=xyz'),{id:'studio',code:'A+B',draft:'xyz'})
  assert.deepEqual(hashRoute('#run'),{id:'run',code:null,draft:null})
  assert.equal(hashRoute('#studio?code=%xx').id,'studio')
  assert.equal(hashRoute('').id,'')
})
test('client JSON escapes paths and includes optional default subject',()=>{
  const path='C:\\My Apps\\sheetflow-mcp.mjs'
  const service=JSON.parse(mcpConfig('https://demo',path,'secret','DEMO')).mcpServers.sheetflow
  assert.deepEqual(service.args,[path])
  assert.deepEqual(service.env,{SHEETFLOW_URL:'https://demo',SHEETFLOW_TOKEN:'secret',SHEETFLOW_SUBJECT:'DEMO'})
  assert.ok(!mcpConfig('https://demo',path,'secret','').includes('SHEETFLOW_SUBJECT'))
  for(const action of ['TOKEN_CREATE','TOKEN_REVOKE','MCP_SYNC_DRAFT'])assert.ok(auditActions[action])
})
test('token management uses browser credentials and fresh CSRF for each mutation',async t=>{
  const fetch=t.mock.method(globalThis,'fetch',async (url,options)=>{
    assert.equal(options.credentials,'same-origin')
    if(url==='/api/csrf')return Response.json({headerName:'X-CSRF-TOKEN',token:'csrf'})
    if(options.method==='GET')return Response.json([])
    assert.equal(options.headers.get('X-CSRF-TOKEN'),'csrf')
    return options.method==='POST'?Response.json({token:'once'}):new Response(null,{status:204})
  })
  assert.deepEqual(await api.tokens(),[])
  assert.equal((await api.createToken({name:'demo'})).token,'once')
  await api.revokeToken(5)
  assert.deepEqual(fetch.mock.calls.map(({arguments:[path,options]})=>options.method+' '+path),
    ['GET /api/me/tokens','GET /api/csrf','POST /api/me/tokens','GET /api/csrf','DELETE /api/me/tokens/5'])
})

test('remote connector sends credentials only in the bearer header',async()=>{
  const {remoteMcpConfig}=await import('../src/platform.js')
  const url='https://demo:28766/api/mcp/rpc'
  assert.deepEqual(JSON.parse(remoteMcpConfig(url,'secret')).mcpServers.sheetflow,
    {url,headers:{Authorization:'Bearer secret'}})
})
