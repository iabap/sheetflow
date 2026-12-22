export const roles={ADMIN:'管理员',DESIGNER:'设计者',OPERATOR:'使用员'}
export const cycles={NEVER:'永不重置',YEARLY:'按年重置',MONTHLY:'按月重置',DAILY:'按日重置'}
const two=n=>String(n).padStart(2,'0')
export function timestamp(value){
  const date=new Date(value)
  return date.getFullYear()+'-'+two(date.getMonth()+1)+'-'+two(date.getDate())+' '+two(date.getHours())+':'+two(date.getMinutes())
}
export function author(template){
  return [template.createdByName,timestamp(template.createdAt),visibilityLabels[template.visibility]||'团队共享'].join(' · ')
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

export const visibilityLabels={SHARED:'团队共享',RESTRICTED:'指定成员',PRIVATE:'仅自己'}
export const auditActions={
  TOKEN_CREATE:'创建访问令牌',TOKEN_REVOKE:'撤销访问令牌',MCP_SYNC_DRAFT:'MCP 同步草稿',
  USER_CREATE:'创建用户',USER_UPDATE:'修改用户',USER_PASSWORD_RESET:'重置密码',USER_PASSWORD_CHANGE:'修改密码',
  SUBJECT_CREATE:'新增主体',TEMPLATE_SAVE:'保存模板',TEMPLATE_CLONE:'克隆模板',TEMPLATE_ROLLBACK:'回滚模板',
  TEMPLATE_ARCHIVE:'归档模板',TEMPLATE_RESTORE:'恢复模板',TEMPLATE_DELETE:'删除模板',TEMPLATE_GRANT_UPDATE:'修改模板权限',
  MODEL_CREATE:'新增模型',MODEL_UPDATE:'修改模型',MODEL_DELETE:'删除模型',
  SERIAL_CREATE:'新增流水号规则',SERIAL_UPDATE:'修改流水号规则',SERIAL_DELETE:'删除流水号规则',
  RUN_CLEANUP:'清理归档',RUN_DOWNLOAD_OTHER:'下载他人归档',CREATE_SUBJECT:'创建主体（历史）',
  PUBLISH_PROFILE:'发布方案',PREVIEW:'预览批次',GENERATE_TEST:'生成测试文件',DOWNLOAD_TEST:'下载测试文件'
}
export function grantMembers({candidates,grants}){
  const permissions=new Map(grants.map(g=>[g.username,g.permission]))
  return candidates.map(user=>({...user,selected:permissions.has(user.username),
    permission:user.role!=='OPERATOR'&&permissions.get(user.username)==='EDIT'?'EDIT':'USE'}))
}
export function settingsTabs(admin){
  return {...(admin?{models:'模型接入',serials:'流水号规则',subjects:'主体管理',users:'用户管理',storage:'存储与清理',audit:'审计日志'}:{}),account:'个人账号'}
}

export function hashRoute(hash){
  const [id,...query]=hash.replace(/^#/,'').split('?')
  const params=new URLSearchParams(query.join('?'))
  return {id,code:params.get('code'),draft:params.get('draft')}
}

export function mcpConfig(origin,script,token,code){
  const env={SHEETFLOW_URL:origin,SHEETFLOW_TOKEN:token}
  if(code)env.SHEETFLOW_SUBJECT=code
  return JSON.stringify({mcpServers:{sheetflow:{command:'node',args:[script],env}}},null,2)
}

export function remoteMcpConfig(url,token){
  return JSON.stringify({mcpServers:{sheetflow:{url,headers:{Authorization:'Bearer '+token}}}},null,2)
}
