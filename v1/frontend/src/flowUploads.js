import {remoteFile,localFile} from './flowDrafts.js'
import {shallowRef} from 'vue'
import {executionKey} from './assistantReview.js'

// File identity matters: two local workbooks may have identical names, sizes and timestamps.
let handles=new WeakMap()
export const transfer=shallowRef(null)
const active=new Map()
export function forgetUploads(){active.clear();handles=new WeakMap();transfer.value=null}
const stage=path=>path.endsWith('/inspect')||path.endsWith('/layout')?'正在解析工作簿':
  path.endsWith('/trial')?'正在计算并生成预览':path.endsWith('/jobs')?'正在提交导出任务':
  path.endsWith('/save')?'正在校验并保存模板':path.endsWith('/workspace')?'正在准备助手数据':'正在处理数据'

export async function withUploads(path,body,upload,send,progress){
  const files=[...body].filter(([,v])=>typeof v!=='string')
  if(!files.length)return send(body)
  const code=body.get('code')
  const operation={}
  const session=handles
  function show(label,percent){
    if(session!==handles)return
    if(progress){progress(percent);return}
    active.delete(operation)
    active.set(operation,{operation,label,percent})
    transfer.value=active.get(operation)
  }
  try{
    for(let attempt=0;attempt<2;attempt++){
      const data=new FormData(),ids={},used=[]
      for(const [name,value] of body)if(typeof value==='string')data.append(name,value)
      for(const [i,[field,file]] of files.entries()){
        const kind=field==='layout'||field==='reference'?field:'source'
        const saved=remoteFile(file)
        if(saved){
          if(saved.code!==code||data.has('draftSourceId')&&data.get('draftSourceId')!==saved.draftId)
            throw Error('请重新打开对应主体的草稿')
          data.set('draftSourceId',saved.draftId)
          ids[field]??=[]
          ids[field].push('draft:'+saved.key)
          continue
        }
        const key=JSON.stringify([code,kind])
        if(!handles.has(file))handles.set(file,new Map())
        const cache=handles.get(file)
        if(!cache.has(key)){
          const label='正在上传 '+(files.length>1?(i+1)+'/'+files.length+' · ':'')+file.name
          show(label,0)
          const form=new FormData()
          form.set('code',code);form.set('kind',kind);form.set('file',localFile(file))
          const pending=upload(form,p=>show(label,p)).then(({id})=>{
            if(!id)throw Error('没有收到临时文件编号，请重新选择文件。')
            return id
          })
          cache.set(key,pending)
          pending.catch(()=>{if(cache.get(key)===pending)cache.delete(key)})
        }
        const pending=cache.get(key),id=await pending
        used.push({cache,key,pending,id})
        ids[field]??=[]
        ids[field].push(id)
      }
      data.set('uploadIds',JSON.stringify(ids))
      show(stage(path))
      try{return await send(data)}
      catch(e){
        // Only the server's explicit pre-execution rejection is safe to resubmit.
        if(attempt||e.status!==410||!e.missingUploads?.length)throw e
        for(const {cache,key,pending,id} of used)if(e.missingUploads.includes(id)&&cache.get(key)===pending)cache.delete(key)
      }
    }
  }finally{
    active.delete(operation)
    if(transfer.value?.operation===operation)transfer.value=[...active.values()].at(-1)??null
  }
}

// One successful preview per mounted editor. Never memoize a save, an export, or a serial number.
export function trialMemo(){
  let last
  return async (body,run,template=null)=>{
    const plan=body.has('plan')?JSON.parse(body.get('plan')):null
    if(template?.serialRule||plan?.serialRule||plan?.split?.serialRule)return run(body)
    const key=JSON.stringify([body.get('code'),template?.id,template?.revision,body.get('overrides'),
      body.get('previewIndex')||'0',plan&&executionKey(plan)])
    const files=[...body].filter(([,v])=>typeof v!=='string')
    if(last?.key===key && Date.now()-last.time<300000 && files.length===last.files.length &&
       files.every(([field,f],i)=>field===last.files[i][0]&&f===last.files[i][1]))return last.value
    const value=await run(body)
    if(!value.error&&value.workbook)last={key,files,value,time:Date.now()}
    return value
  }
}
