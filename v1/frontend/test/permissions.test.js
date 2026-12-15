import test from 'node:test'
import assert from 'node:assert/strict'
import {settingsTabs,grantMembers,author,visibilityLabels,auditActions} from '../src/platform.js'
import {api} from '../src/api.js'

test('管理员设置与个人账号隔离，指定成员显示正确',()=>{
  assert.deepEqual(Object.keys(settingsTabs(false)),['account'])
  assert.deepEqual(Object.keys(settingsTabs(true)),['models','serials','subjects','users','storage','audit','account'])
  assert.equal(visibilityLabels.RESTRICTED,'指定成员')
  assert.match(author({createdAt:0,visibility:'RESTRICTED'}),/指定成员/)
  assert.equal(auditActions.RUN_DOWNLOAD_OTHER,'下载他人归档')
})
test('已降权成员不能继续以编辑身份提交，未分配用户不默认勾选',()=>{
  const candidates=['OPERATOR','DESIGNER','ADMIN'].map((role,i)=>({role,username:String(i)}))
  const grants=['0','1','stale'].map(username=>({username,permission:'EDIT'}))
  assert.deepEqual(grantMembers({candidates,grants}).map(m=>[m.selected,m.permission]),[[true,'USE'],[true,'EDIT'],[false,'USE']])
})
test('授权更新带 CSRF，主体与审计筛选正确编码',async t=>{
  const calls=[]
  t.mock.method(globalThis,'fetch',async(path,options)=>{
    calls.push({path,...options})
    return Response.json({headerName:'X-CSRF',token:'token'})
  })
  await api.subjects()
  await api.createSubject({code:'AB',name:'研发 & 测试'})
  await api.flowGrants('AB',3)
  const body={visibility:'RESTRICTED',grants:[]}
  await api.saveFlowGrants('AB',3,body)
  await api.auditLogs({q:'a&b',page:1})
  assert.equal(calls[0].path,'/api/subjects')
  assert.equal(calls[2].body.get('name'),'研发 & 测试')
  assert.equal(calls[3].path,'/api/flows/3/grants?code=AB')
  assert.equal(calls[5].path,calls[3].path)
  assert.equal(calls[5].method,'PUT')
  assert.equal(calls[5].headers.get('X-CSRF'),'token')
  assert.deepEqual(JSON.parse(calls[5].body),body)
  assert.equal(calls[6].path,'/api/audit?q=a%26b&page=1')
})
