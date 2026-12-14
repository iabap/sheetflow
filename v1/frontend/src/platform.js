export const roles={ADMIN:'管理员',DESIGNER:'设计者',OPERATOR:'使用员'}
export const cycles={NEVER:'永不重置',YEARLY:'按年重置',MONTHLY:'按月重置',DAILY:'按日重置'}
const two=n=>String(n).padStart(2,'0')
export function timestamp(value){
  const date=new Date(value)
  return date.getFullYear()+'-'+two(date.getMonth()+1)+'-'+two(date.getDate())+' '+two(date.getHours())+':'+two(date.getMinutes())
}
export function author(template){
  return [template.createdByName,timestamp(template.createdAt),template.visibility==='PRIVATE'?'仅自己':'团队共享'].join(' · ')
}
export function preview(rule,date=new Date()){
  const n=Math.max(rule.rangeStart,Number(rule.currentValue||0)+1)
  if(n>rule.rangeEnd)return '号段已用完'
  const stamp=timestamp(date).slice(0,10).replaceAll('-','')
  const segment=rule.dateFormat==='NONE'?'':stamp.slice(0,rule.dateFormat.length)
  return [rule.prefix,segment,String(n).padStart(Math.min(12,rule.padWidth),'0')].filter(Boolean).join(rule.separator)
}

export function pageInfo(page,totalPages,total){
  const pages=Math.max(1,totalPages)
  const index=Math.max(0,Math.min(page,pages-1))
  return {label:'第 '+(index+1)+' / '+pages+' 页 · 共 '+total+' 条',prev:index>0,next:index+1<pages}
}
export function formatBytes(bytes){
  let n=Math.max(0,Number(bytes)||0),i=0
  const units=['B','KB','MB','GB','TB','PB']
  while(n>=1024&&i<units.length-1){n/=1024;i++}
  return Number(n.toFixed(2))+' '+units[i]
}
export const diffStatus={ADDED:'新增',MODIFIED:'修改',REMOVED:'移除',UNCHANGED:'未变更'}
export function diffGroups(diff){
  const groups=[['sources','数据源'],['steps','加工步骤'],['outputs','输出表'],['bindings','模板标注']]
    .map(([key,title])=>({title,items:diff[key]}))
  const {status,before,after}=diff.split
  groups.push({title:'文件拆分',items:status==='UNCHANGED'?[]:[{key:'拆分规则',status,beforeSummary:before,afterSummary:after}]})
  groups.push({title:'版式文件',items:diff.layoutChanged?[{key:'Excel 版式已变更',status:'MODIFIED'}]:[]})
  return groups
}
