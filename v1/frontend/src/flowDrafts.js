// A filename is not an identity. Only files returned by this draft can be retained.
const draftFiles=new WeakMap()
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
