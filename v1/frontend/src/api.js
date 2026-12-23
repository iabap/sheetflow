import {withUploads,forgetUploads} from './flowUploads.js'

export const LOGIN_PATH = '/login'

export class ApiError extends Error {
  constructor(message, status = 0) {
    super(message)
    this.status = status
  }
}

// Fetch has no upload progress events. Use XHR only for the initial same-origin file transfer.
function uploadFile(path,body,headers,progress){
  return new Promise((resolve,reject)=>{
    const xhr=new XMLHttpRequest()
    xhr.open('POST',path)
    headers.forEach((value,name)=>xhr.setRequestHeader(name,value))
    xhr.upload.onprogress=e=>{if(e.lengthComputable)progress(Math.floor(e.loaded/e.total*100))}
    xhr.onerror=xhr.onabort=xhr.ontimeout=()=>reject(Error())
    xhr.onload=()=>resolve(new Response(xhr.responseText,{status:xhr.status,headers:{
      'Content-Type':xhr.getResponseHeader('Content-Type')||''
    }}))
    xhr.send(body)
  })
}

async function request(path, { progress, method = 'GET', body, accept = 'application/json', csrf } = {}) {
  const headers = new Headers({ Accept: accept })
  if (typeof body === 'string') headers.set('Content-Type','application/json')
  if (csrf) headers.set(csrf.headerName, csrf.token)
  let response
  try {
    response = progress && typeof XMLHttpRequest!=='undefined' ? await uploadFile(path,body,headers,progress) : await fetch(path, { method, body, headers, credentials: 'same-origin', redirect: 'manual', cache: 'no-store' })
  } catch {
    throw new ApiError('无法连接到服务，请稍后重试。')
  }
  if (response.type === 'opaqueredirect' || response.status === 401 || (response.status >= 300 && response.status < 400)) {
    throw new ApiError('尚未登录或会话已过期，请先登录。', 401)
  }
  if (response.status === 403) throw new ApiError('当前账号没有执行此操作的权限，或安全令牌已失效。请确认权限，必要时重新登录。', 403)
  if (!response.ok) {
    const data = await response.json().catch(() => null)
    const message = [data?.detail, data?.message, data?.error].find(value => typeof value === 'string' && value.trim())
    const failure=new ApiError(message || `请求未成功（HTTP ${response.status}）。`, response.status)
    if(response.status===410 && data?.code==='UPLOAD_EXPIRED' && Array.isArray(data.missing))failure.missingUploads=data.missing
    if(response.status===422 && data?.code==='HEADER_MAPPING_REQUIRED') failure.sample=data.sample
    throw failure
  }
  return response
}

async function json(response) {
  if (response.status === 204) return null
  if (!(response.headers.get('Content-Type') || '').includes('json')) {
    throw new ApiError('服务返回了非 JSON 响应，请确认前端由 Spring 同源提供。')
  }
  try {
    return await response.json()
  } catch {
    throw new ApiError('服务返回的 JSON 无法读取。')
  }
}

const get = async path => json(await request(path))
const send = async (path, body, accept, method='POST',progress) => {
  // Fetch a fresh session token for each mutation; never retry a POST automatically.
  const csrf = await get('/api/csrf')
  if (typeof csrf?.headerName !== 'string' || !csrf.headerName || typeof csrf?.token !== 'string' || !csrf.token) {
    throw new ApiError('未取得安全令牌，操作未提交。')
  }
  return request(path, { method, body, csrf, accept, progress })
}
const postResponse = (path,body,accept,method='POST',progress)=>{
  if(method==='POST'&&path.startsWith('/api/flows/')&&body instanceof FormData)
    return withUploads(path,body,async(form,progress)=>json(await send('/api/flows/uploads',form,'application/json','POST',progress)),
      prepared=>send(path,prepared,accept),progress)
  return send(path,body,accept,method)
}
const post = async (path, body) => json(await postResponse(path, body))

const batchPath = id => `/api/batches/${encodeURIComponent(id)}`
const profilePath = id => `/api/profiles/${encodeURIComponent(id)}`

export function downloadName(disposition, fallback) {
  const extended = /(?:^|;)\s*filename\*\s*=\s*UTF-8'[^']*'([^;]+)/i.exec(disposition)
  let name
  if (extended) {
    try { name = decodeURIComponent(extended[1].trim()) } catch { /* use ASCII filename */ }
  }
  if (!name) name = /(?:^|;)\s*filename\s*=\s*(?:"([^"]*)"|([^;]+))/i.exec(disposition)?.slice(1).find(Boolean)?.trim()
  return name?.replace(/[\\/\x00-\x1f\x7f]/g, '_') || fallback
}

async function download(path, accept, fallback) {
  const response = await request(path, { accept })
  return saveFile(response, accept, fallback)
}
async function saveFile(response, accept, fallback) {
  const type = response.headers.get('Content-Type') || ''
  if (!type.includes(accept) && !type.includes('application/octet-stream')) {
    throw new ApiError('服务未返回预期的文件。')
  }
  const url = URL.createObjectURL(await response.blob())
  const link = document.createElement('a')
  link.href = url
  link.download = downloadName(response.headers.get('Content-Disposition') || '', fallback)
  document.body.append(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

const xlsx = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
async function mutate(path,method,data){
  return json(await postResponse('/api/'+path,JSON.stringify(data),'application/json',method))
}
export const api = {
  tokens:()=>get('/api/me/tokens'),
  createToken:data=>mutate('me/tokens','POST',data),
  revokeToken:id=>mutate('me/tokens/'+encodeURIComponent(id),'DELETE'),
  masking:()=>get('/api/me/masking'),
  saveMasking:terms=>mutate('me/masking','PUT',{terms}),
  logout:()=>postResponse('/logout').finally(forgetUploads),
  models:(all=false)=>get('/api/models'+(all?'?all=true':'')),
  tags:baseUrl=>get('/api/models/ollama/tags?'+new URLSearchParams({baseUrl})),
  testModel:id=>mutate('models/'+id+'/test','POST'),
  serials:()=>get('/api/serials'),
  subjects:()=>get('/api/subjects'),
  createSubject:({code,name})=>post('/api/subjects',new URLSearchParams({code,name})),
  flowGrants:(code,id)=>get('/api/flows/'+id+'/grants?'+new URLSearchParams({code})),
  saveFlowGrants:(code,id,data)=>mutate('flows/'+id+'/grants?'+new URLSearchParams({code}),'PUT',data),
  auditLogs:filters=>get('/api/audit?'+new URLSearchParams(filters)),
  users:()=>get('/api/users'),
  changePassword:data=>mutate('users/me/password','POST',data),
  saveSetting:(type,data)=>mutate(type+(data.id?'/'+data.id:''),data.id?'PUT':'POST',data),
  removeSetting:(type,id)=>mutate(type+'/'+id,'DELETE'),
  flowJobCreate:body=>post('/api/flows/jobs',body),
  flowRunJobCreate:(id,body)=>post('/api/flows/run/'+id+'/jobs',body),
  flowJobs:()=>get('/api/flows/jobs'),
  flowJob:id=>get('/api/flows/jobs/'+id),
  flowJobCancel:id=>post('/api/flows/jobs/'+id+'/cancel'),
  storage:()=>get('/api/flows/runs/storage'),
  cleanup:olderThanDays=>mutate('flows/runs/cleanup','POST',{olderThanDays}),
  runs:filters=>get('/api/flows/runs?'+new URLSearchParams(filters)),
  archive:run=>download('/api/flows/runs/'+run.id+'/download',run.outputType==='ZIP'?'application/zip':xlsx,run.outputFilename),
  csrf: () => get('/api/csrf'),
  flows:(code,includeArchived=false)=>get('/api/flows?'+new URLSearchParams({code,includeArchived})),
  runnableFlows:(code,includeArchived=false)=>get('/api/flows/runnable?'+new URLSearchParams({code,includeArchived})),
  archiveFlow:(code,id,archived)=>mutate('flows/'+id+'/archive?'+new URLSearchParams({code,archived}),'POST'),
  deleteFlow:(code,id)=>mutate('flows/'+id+'?'+new URLSearchParams({code}),'DELETE'),
  cloneFlow:(code,id,data)=>mutate('flows/'+id+'/clone?'+new URLSearchParams({code}),'POST',data),
  rollbackFlow:(code,id,changeNote)=>mutate('flows/'+id+'/rollback?'+new URLSearchParams({code}),'POST',{changeNote}),
  diffFlow:(code,id,compareTo)=>get('/api/flows/'+id+'/diff?'+new URLSearchParams({code,compareTo})),
  runFlowDiagnose: (id,body) => post('/api/flows/run/'+id+'/diagnose',body),
  runFlowDiagnoseExport: async (id,body) =>
    saveFile(await postResponse('/api/flows/run/'+id+'/diagnose/export',body,xlsx),xlsx,'体检核对清单.xlsx'),
  runFlowTrial: (id,body) => post('/api/flows/run/'+id+'/trial',body),
  runFlowExport: async (id,body) => {
    const response=await postResponse('/api/flows/run/'+id+'/export',body,xlsx+', application/zip')
    const split=response.headers.get('Content-Type')?.includes('application/zip')
    return saveFile(response,split?'application/zip':xlsx,split?'批量导出.zip':'加工结果.xlsx')
  },
  runFlowLayout: (id,code) => download('/api/flows/run/'+id+'/layout?'+new URLSearchParams({code}),xlsx,'已保存版式.xlsx'),
  inspectSource: async (code,file,sheetIndex,header,progress)=>{
    const body=new FormData()
    body.set('code',code);body.set('file',file)
    if(sheetIndex!=null)body.set('sheetIndex',sheetIndex)
    if(header!=null)body.set('header',header)
    return json(await postResponse('/api/flows/inspect',body,undefined,'POST',progress))
  },
  flowExample: async (code,key,label) => {
    const res=await request('/api/flows/example?'+new URLSearchParams({code,key}),{accept:xlsx})
    return new File([await res.blob()],label+'.xlsx',{type:xlsx})
  },
  inspectLayout: (code,file)=>{
    const body=new FormData()
    body.set('code',code);body.set('layout',file)
    return post('/api/flows/layout',body)
  },
  savedLayout: async (code,id)=>{
    const response=await request('/api/flows/layout/'+id+'?'+new URLSearchParams({code}),{accept:xlsx})
    return new File([await response.blob()],'已保存版式.xlsx',{type:xlsx})
  },
  startAssistant:(code,body)=>mutate('flows/agent/tasks?'+new URLSearchParams({code}),'POST',body),
  assistantStatus:(code,id)=>get('/api/flows/agent/tasks/'+encodeURIComponent(id)+'?'+new URLSearchParams({code})),
  pauseAssistant:(code,id)=>mutate('flows/agent/tasks/'+encodeURIComponent(id)+'?'+new URLSearchParams({code}),'DELETE'),
  addAssistantNote:(code,id,text)=>mutate('flows/agent/tasks/'+encodeURIComponent(id)+'/note?'+new URLSearchParams({code}),'POST',{text}),
  createAgentWorkspace:body=>post('/api/flows/agent/workspace',body),
  deleteAgentWorkspace:id=>mutate('flows/agent/workspace/'+encodeURIComponent(id),'DELETE'),
  flowTrial: body => post('/api/flows/trial',body),
  flowDrafts:code=>get('/api/flows/drafts?'+new URLSearchParams({code})),
  flowDraft:(code,id)=>get('/api/flows/drafts/'+encodeURIComponent(id)+'?'+new URLSearchParams({code})),
  flowDraftFile:async(code,id,key,name)=>{
    const path='/api/flows/drafts/'+encodeURIComponent(id)+'/files/'+encodeURIComponent(key)
    const response=await request(path+'?'+new URLSearchParams({code}),{accept:'application/octet-stream'})
    return new File([await response.blob()],name)
  },
  saveFlowDraft:(body,id)=>post('/api/flows/drafts'+(id?'/'+encodeURIComponent(id):''),body),
  deleteFlowDraft:(code,id)=>mutate('flows/drafts/'+encodeURIComponent(id)+'?'+new URLSearchParams({code}),'DELETE'),
  summarizeFlow:data=>post('/api/flows/summarize',JSON.stringify(data)),
  flowSave: body => post('/api/flows/save',body),
  flowExport: async body => {
    const split=!!JSON.parse(body.get('plan')).split
    const type=split?'application/zip':xlsx
    return saveFile(await postResponse('/api/flows/export',body,type),type,split?'批量导出.zip':'加工结果.xlsx')
  },
  trial: body => post('/api/schemes/trial',body),
  profiles: () => get('/api/profiles'),
  standardTemplate: id => download('/api/schemes/template/standard?'+new URLSearchParams({profileId:id}),xlsx,'询证函标准模板.xlsx'),
  standardFile: async id => {
    const response = await request('/api/schemes/template/standard?' + new URLSearchParams({profileId:id}), {accept:xlsx})
    return new File([await response.blob()], '询证函标准模板.xlsx', {type:xlsx})
  },
  importLayout: async body => {
    const response=await postResponse('/api/schemes/template/layout',body,xlsx)
    return new File([await response.blob()],'导入版式.xlsx',{type:xlsx})
  },
  editTemplate: async (body,edits) => {
    body.set('edits',new Blob([JSON.stringify(edits)],{type:'application/json'}))
    const response=await postResponse('/api/schemes/template/edit',body,xlsx)
    return new File([await response.blob()],'在线标注模板.xlsx',{type:xlsx})
  },
  downloadTemplate: file => saveFile(new Response(file,{headers:{'Content-Type':xlsx}}),xlsx,file.name),
  viewTemplate: body => post('/api/schemes/template/view', body),
  validateTemplate: body => post('/api/schemes/template/validate', body),
  previewTemplate: async body => saveFile(await postResponse('/api/schemes/template/preview', body, xlsx), xlsx, '询证函预览样张.xlsx'),
  logo: id => profilePath(id) + '/logo',
  publish: (id, body) => post(profilePath(id) + '/versions', body),
  access: () => get('/api/access'),
  versions: id => get(profilePath(id)+'/versions'),
  addSubject: (code,name) => post('/api/subjects',new URLSearchParams({code,name})),
  inspect: (profileId,kind,file,settings=false) => {const body=new FormData();body.append('profileId',profileId);body.append('kind',kind);body.append('file',file);return post(settings?'/api/schemes/sample-headers':'/api/batches/inspect',body)},
  batches: (filters={}) => get('/api/batches'+(Object.keys(filters).length?'?'+new URLSearchParams(filters):'')),
  export: (id,kind) => download(batchPath(id)+'/exports/'+kind,xlsx,kind==='issues'?'异常明细.xlsx':'内测发函台账.xlsx'),
  batch: id => get(batchPath(id)),
  preview: body => post('/api/batches', body),
  generate: id => post(batchPath(id) + '/generate'),
  download: id => download(batchPath(id) + '/download', 'application/zip', `内测批次-${id}.zip`),
  sample: kind => download(`/api/samples/${encodeURIComponent(kind)}`, xlsx, `合成样例-${kind}.xlsx`),
}
