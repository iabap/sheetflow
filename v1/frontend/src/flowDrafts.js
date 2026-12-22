// A filename is not an identity. Only files returned by this draft can be retained.
const draftFiles=new WeakMap()
// Only metadata crosses the network when a draft opens. The File keeps FormData
// ordering and identity; withUploads encodes the reference instead of its body.
const remote=new WeakMap(),local=new WeakMap()
export function draftReference(code,draftId,entry){
  if(!entry)return null
  const file=new File([],entry.name)
  Object.defineProperty(file,'size',{value:entry.size})
  remote.set(file,{code,draftId,key:entry.key})
  return tagDraftFile(file,draftId,entry.key)
}
export const remoteFile=file=>remote.get(file)
export const localFile=file=>local.get(file)||file
export function downloadFile(file){
  const saved=remoteFile(file)
  const link=document.createElement('a')
  link.download=file.name
  if(saved){
    link.href='/api/flows/drafts/'+encodeURIComponent(saved.draftId)+'/files/'+encodeURIComponent(saved.key)+'?'+new URLSearchParams({code:saved.code})
  }else{
    link.href=URL.createObjectURL(localFile(file))
    setTimeout(()=>URL.revokeObjectURL(link.href),1000)
  }
  link.click()
}
// Publishing deletes the draft. Keep a browser copy only at that boundary,
// switching over after a successful commit without disturbing editor watchers.
export async function preparePublication(files,download){
  const copies=await Promise.all([...new Set(files)].filter(remoteFile).map(async file=>{
    const {code,draftId,key}=remoteFile(file)
    const copy=await download(code,draftId,key,file.name)
    if(copy.size!==file.size)throw Error('草稿文件不完整，请重新打开草稿')
    return [file,copy]
  }))
  return ()=>{for(const [file,copy] of copies){remote.delete(file);local.set(file,copy)}}
}
export function tagDraftFile(file,draftId,key){
  draftFiles.set(file,{draftId,key})
  return file
}
export function draftFileKey(file,draftId){
  const saved=draftFiles.get(file)
  return draftId&&saved?.draftId===draftId?saved.key:null
}
export function buildRetainManifest(files,draftId){
  const key=file=>draftFileKey(file,draftId)
  return {sources:files.sources.map(group=>group.map(key)),layout:key(files.layout),reference:key(files.reference)}
}
export function appendDraftFiles(body,files,draftId){
  const keep=buildRetainManifest(files,draftId)
  body.set('retainFiles',JSON.stringify(keep))
  files.sources.forEach((group,i)=>group.forEach((file,j)=>{
    if(!keep.sources[i][j])body.append('source'+i,file)
  }))
  for(const field of ['layout','reference'])if(files[field]&&!keep[field])body.append(field,files[field])
}
export function tagSavedFiles(files,{id,files:saved}){
  files.sources.forEach((group,i)=>group.forEach((file,j)=>tagDraftFile(file,id,saved.sources[i][j].key)))
  for(const field of ['layout','reference'])if(files[field])tagDraftFile(files[field],id,saved[field].key)
}

const storageKey='sheetflow:activeDraft'
function active(user){
  try{
    const entry=JSON.parse(localStorage.getItem(storageKey))
    if(entry?.user===user&&typeof entry.code==='string'&&typeof entry.draftId==='string')return entry
  }catch{ /* The server list remains available if browser storage is disabled. */ }
}
export const activeDraftCode=user=>active(user)?.code
export function readActiveDraft(user,code){
  const entry=active(user)
  return entry?.code===code?entry?.draftId:null
}
export function setActiveDraft(user,code,draftId){
  try{localStorage.setItem(storageKey,JSON.stringify({user,code,draftId}))}catch{}
}
export function clearActiveDraft(user,code,draftId){
  try{if(draftId&&readActiveDraft(user,code)===draftId)localStorage.removeItem(storageKey)}catch{}
}
export function draftChat(ui,chat,pending){
  return JSON.stringify({ui,chat,pending})
}
export function draftSummaryText(draft){
  return [draft.sourceNames?.filter(Boolean).join('、'),draft.fileCount+' 份源文件',draft.stepCount+' 步',
    draft.hasLayout?'自定义版式':'数据工作簿',draft.hasReference?'有参考成品':''].filter(Boolean).join(' · ')
}
export function formatDraftTime(value,timeOnly=false){
  const date=new Date(value)
  if(!value||!Number.isFinite(date.getTime()))return ''
  const pad=n=>String(n).padStart(2,'0')
  const time=pad(date.getHours())+':'+pad(date.getMinutes())
  return timeOnly?time:date.getFullYear()+'-'+pad(date.getMonth()+1)+'-'+pad(date.getDate())+' '+time
}
export function meaningfulDraft({fileCount,layout,reference,plan,choice,assistant}){
  return !!(fileCount||layout||reference||plan.steps?.length||plan.bindings?.length||(choice==='import'&&assistant))
}
