<script setup>
import McpTokens from './McpTokens.vue'
import MaskingRules from './MaskingRules.vue'
import {computed,inject,ref,watch,reactive} from 'vue'
import {api} from './api.js'
import {roles,cycles,timestamp,preview,formatBytes,auditActions,settingsTabs,pageInfo} from './platform.js'
import {useApiActions} from './useApiActions.js'

const props=defineProps({grants:Object})
const emit=defineEmits(['unauthorized','access'])
const {busy,error,run}=useApiActions(emit)
const tabs=settingsTabs(props.grants.isAdmin)
const subjects=ref([]),audit=ref(null)
const filters=reactive({action:'',q:'',from:'',to:'',size:20})
const pager=computed(()=>audit.value&&pageInfo(audit.value.page,audit.value.totalPages,audit.value.total))
async function fetchAudit(page=0){audit.value=await api.auditLogs({...filters,page})}
function search(page=0){run('audit',()=>fetchAudit(page))}
const requested=inject('settingsTab')
const tab=ref(tabs[requested.value]?requested.value:Object.keys(tabs)[0])
const list=ref([]),dialog=ref(),draft=ref({}),notice=ref(''),tags=ref([]),reset=ref(false),initialCounter=ref(0)
const tests=reactive({}),password=ref({})
const addLabel={subjects:'新增主体',models:'新增模型',serials:'新增流水号规则',users:'新建用户'}
const presets=[
  ['本机 Ollama','http://127.0.0.1:11434','qwen3.6:35b-mlx'],
  ['DeepSeek','https://api.deepseek.com/v1','deepseek-chat'],
  ['通义千问 DashScope','https://dashscope.aliyuncs.com/compatible-mode/v1','qwen-plus'],
  ['OpenAI 兼容','https://api.openai.com/v1','gpt-4o-mini']
]
const defaults={
  models:{name:'',baseUrl:'',modelName:'',provider:'OPENAI_COMPAT',enabled:true,isDefault:false,allowSampleRows:false},
  serials:{name:'',code:'',prefix:'',separator:'-',dateFormat:'YYYY',rangeStart:1,rangeEnd:9999,padWidth:4,resetCycle:'YEARLY',currentValue:0},
  subjects:{code:'',name:''},
  users:{allSubjects:true,subjectCodes:[],username:'',displayName:'',role:'OPERATOR',enabled:true}
}
const title=computed(()=>reset.value?'重置密码':draft.value.id?'编辑'+({users:'用户',serials:'流水号规则',models:'模型'})[tab.value]:addLabel[tab.value])
const storage=ref(null),days=ref(90)
async function load(){
  if(tab.value==='audit')return fetchAudit()
  if(tab.value==='users')subjects.value=await api.subjects()
  if(tab.value==='storage'){
    storage.value=await api.storage()
    days.value=storage.value.retentionDays
  }else if(tab.value!=='account')list.value=await api[tab.value](true)
}
function cleanup(){
  if(!confirm('确认永久删除 '+days.value+' 天前的导出记录、归档文件与已结束任务？此操作无法撤销。'))return
  run('cleanup',async()=>{
    notice.value=''
    const result=await api.cleanup(days.value)
    notice.value='已清理 '+result.deletedRuns+' 条运行记录，释放 '+formatBytes(result.freedBytes)+' 空间，移除 '+result.deletedJobs+' 条已结束任务。'
    storage.value=await api.storage()
  })
}
watch(requested,v=>{if(tabs[v])tab.value=v})
watch(tab,()=>{
  requested.value=tab.value
  list.value=[];storage.value=null;error.value='';notice.value='';password.value={}
  run('load',load)
},{immediate:true})
function modelLimits(provider){
  const local=provider==='OLLAMA'
  return {contextTokens:local?16384:128000,outputTokens:local?4000:32768,taskTokens:1000000,
    timeoutSeconds:1800,maxRounds:30,autoContext:true,retryTruncated:true,staged:true}
}
function edit(item,resetOnly=false){
  error.value='';notice.value='';tags.value=[];reset.value=resetOnly
  draft.value={...(item||defaults[tab.value]),apiKey:'',password:''}
  if(tab.value==='models')draft.value.limits={...modelLimits(draft.value.provider),...item?.limits}
  if(tab.value==='users')draft.value.subjectCodes=[...draft.value.subjectCodes]
  if(tab.value==='serials'){
    const current=item?.usedInRange?item.rangeStart+item.usedInRange-1:0
    draft.value.currentValue=initialCounter.value=current
  }
  dialog.value.showModal()
}
function preset([name,baseUrl,modelName]){
  Object.assign(draft.value,{name,baseUrl,modelName,provider:name==='本机 Ollama'?'OLLAMA':'OPENAI_COMPAT',apiKey:'',allowSampleRows:false})
  draft.value.limits=modelLimits(draft.value.provider)
  tags.value=[]
}
function readTags(){
  run('tags',async()=>{
    tags.value=await api.tags(draft.value.baseUrl)
    if(!tags.value.length)error.value='未找到已安装的模型'
  })
}
function save(item){
  run('save',async()=>{
    const data={...item}
    if(tab.value==='serials'&&data.id&&data.currentValue===initialCounter.value)delete data.currentValue
    if(tab.value==='subjects'){
      await api.createSubject(data)
      emit('access',await api.access())
    }else await api.saveSetting(tab.value,data)
    delete tests[item.id]
    dialog.value.close()
    notice.value='已保存'
    await load()
    if(tab.value==='users'&&item.username===props.grants.user.username)location.reload()
  })
}
function remove(item){
  if(!confirm('确认删除「'+item.name+'」？'))return
  run('delete',async()=>{await api.removeSetting(tab.value,item.id);await load()})
}
function test(item){
  run('test'+item.id,async()=>{tests[item.id]=await api.testModel(item.id)})
}
function change(){
  run('change',async()=>{
    const {currentPassword,newPassword,confirm}=password.value
    if(newPassword!==confirm)throw Error('两次输入的新密码不一致')
    await api.changePassword({currentPassword,newPassword})
    password.value={};notice.value='密码已修改，下次登录请使用新密码。'
  })
}
function close(){draft.value={};error.value='';tags.value=[]}
</script>

<template>
<section class="panel platform settings">
  <header class="section-head"><h1>系统设置</h1></header>
  <div class="layout">
    <aside aria-label="设置分类">
      <button v-for="(label,key) in tabs" :key="key" :aria-pressed="tab===key" :disabled="!!busy" @click="tab=key">{{label}}</button>
    </aside>
    <div class="content">
      <header class="section-head">
        <h2>{{tabs[tab]}}</h2>
        <button v-if="addLabel[tab]" class="primary" :disabled="!!busy" @click="edit()">＋ {{addLabel[tab]}}</button>
      </header>
      <p v-if="error&&!dialog?.open" role="alert">{{error}}</p>
      <p v-if="notice" role="status">{{notice}}</p>
      <p v-if="busy==='load'">正在读取…</p>
      <p v-else-if="addLabel[tab]&&!list.length&&!error" class="empty-state">暂无配置</p>
      <div v-if="tab==='models'" :inert="!!busy">
        <article v-for="m in list" :key="m.id">
          <div>
            <div class="tools"><b>{{m.name}}</b><span class="tag">{{m.provider==='OLLAMA'?'Ollama':'OpenAI 兼容'}}</span>
              <span v-if="m.allowSampleRows" class="tag">样本可读</span><span v-if="m.isDefault" class="tag green">默认</span><span v-if="!m.enabled" class="tag">停用</span>
            </div>
            <p>{{m.baseUrl}}</p><div class="tools"><code>{{m.modelName}}</code><small>{{m.hasApiKey?'已配置 Key '+m.apiKeyMask:'无需 Key'}}</small></div>
            <p v-if="tests[m.id]" :class="tests[m.id].ok?'success':'bad'">{{tests[m.id].message}} · {{tests[m.id].latencyMs}}ms</p>
          </div>
          <div class="tools">
            <button @click="test(m)">{{busy==='test'+m.id?'连接中…':'测试连接'}}</button>
            <button v-if="!m.isDefault&&m.enabled" @click="save({...m,isDefault:true})">设为默认</button>
            <button @click="edit(m)">编辑</button><button class="danger" @click="remove(m)">删除</button>
          </div>
        </article>
      </div>
      <div v-if="tab==='serials'" :inert="!!busy">
        <article v-for="r in list" :key="r.id">
          <div>
            <div class="tools"><b>{{r.name}}</b><span class="tag">{{r.code}}</span><small>下一个</small><code>{{r.nextPreview||'已用完'}}</code></div>
            <p>号段 {{r.rangeStart}} ~ {{r.rangeEnd}} · 当前 {{r.usedInRange?r.rangeStart+r.usedInRange-1:0}} · 剩余 {{r.remaining.toLocaleString()}} · {{cycles[r.resetCycle]}}</p>
            <progress :max="r.remaining+r.usedInRange" :value="r.usedInRange" aria-label="号段用量"></progress>
          </div>
          <div class="tools"><button @click="edit(r)">编辑</button><button class="danger" @click="remove(r)">删除</button></div>
        </article>
      </div>
      <div v-if="tab==='subjects'" class="table-scroll">
        <table aria-label="主体管理"><thead><tr><th>编码</th><th>名称</th><th>模板数</th><th>启用用户数</th></tr></thead>
          <tbody><tr v-for="s in list" :key="s.id"><td>{{s.code}}</td><td>{{s.name}}</td><td>{{s.templateCount}}</td><td>{{s.userCount}}</td></tr></tbody>
        </table>
      </div>
      <section v-if="tab==='audit'" :inert="!!busy">
        <form class="tools" @submit.prevent="search()">
          <select aria-label="动作类型" v-model="filters.action"><option value="">全部动作</option>
            <option v-for="(label,key) in auditActions" :key="key" :value="key">{{label}}</option>
          </select>
          <input type="search" aria-label="关键词" placeholder="人员、主体、对象或详情" v-model.trim="filters.q">
          <input type="date" aria-label="开始日期" v-model="filters.from"> 至 <input type="date" aria-label="结束日期" v-model="filters.to">
          <button class="primary">查询</button>
        </form>
        <div class="table-scroll" v-if="audit">
          <table aria-label="审计日志"><thead><tr><th>时间</th><th>操作人</th><th>动作</th><th>主体</th><th>对象</th><th>详情</th></tr></thead>
            <tbody><tr v-for="e in audit.items" :key="e.id">
              <td>{{timestamp(e.createdAt)}}</td><td>{{e.actorName}} ({{e.actor}})</td><td>{{auditActions[e.actionCode]||e.actionCode}}</td>
              <td>{{e.subjectCode||'—'}}</td><td>{{e.objectId||'—'}}</td><td>{{e.detail||'—'}}</td>
            </tr></tbody>
          </table>
          <p v-if="!audit.total">没有匹配的审计记录</p>
          <div class="tools">{{pager.label}} <button :disabled="!pager.prev" @click="search(audit.page-1)">上一页</button>
            <button :disabled="!pager.next" @click="search(audit.page+1)">下一页</button></div>
        </div>
      </section>
      <div v-if="tab==='users'" class="table-scroll" :inert="!!busy">
        <table aria-label="用户管理"><thead><tr><th>账号</th><th>姓名</th><th>角色</th><th>数据主体</th><th>状态</th><th>创建时间</th><th>操作</th></tr></thead>
          <tbody><tr v-for="u in list" :key="u.id">
            <td><b>{{u.username}}</b></td><td>{{u.displayName}}</td><td><span class="tag">{{roles[u.role]}}</span></td>
            <td>{{u.allSubjects?'全部主体':u.subjectCodes.join('、')||'未分配'}}</td>
            <td :class="{success:u.enabled}">{{u.enabled?'启用':'停用'}}</td><td><time>{{timestamp(u.createdAt)}}</time></td>
            <td><div class="tools"><button @click="edit(u)">编辑</button><button @click="edit(u,true)">重置密码</button>
              <button :disabled="u.username===grants.user.username" :title="u.username===grants.user.username?'不能停用当前登录账号':undefined" @click="save({...u,enabled:!u.enabled})">{{u.enabled?'停用':'启用'}}</button></div></td>
          </tr></tbody>
        </table>
      </div>
      <section v-if="tab==='storage'&&storage" class="storage">
        <dl class="stats">
          <div><dt>归档记录数</dt><dd>{{storage.runCount.toLocaleString()}}</dd></div>
          <div><dt>占用磁盘空间</dt><dd>{{formatBytes(storage.totalBytes)}}</dd></div>
          <div><dt>默认保留天数</dt><dd>{{storage.retentionDays}} 天</dd></div>
          <div><dt>最早归档时间</dt><dd>{{storage.oldestRunAt?timestamp(storage.oldestRunAt):'暂无归档'}}</dd></div>
        </dl>
        <form @submit.prevent="cleanup">
          <h3>清理过期归档</h3>
          <p>系统每天 03:30 自动清理。当前有 {{storage.activeJobCount}} 个任务进行中，清理不会中断这些任务。</p>
          <label>清理 <input aria-label="保留天数" type="number" required min="1" max="3650" v-model.number="days"> 天前的归档记录与已完成任务</label>
          <small>清理会永久删除相应的导出文件和记录，也会移除已失败、已取消的任务。手动清理不会改变默认保留天数。</small>
          <button class="primary" :disabled="!!busy">{{busy==='cleanup'?'正在清理…':'立即清理过期归档'}}</button>
        </form>
      </section>
      <div v-if="tab==='account'">
        <article><div class="tools"><b>{{grants.user.displayName}}</b>账号 {{grants.user.username}} <span class="tag green">{{roles[grants.user.role]}}</span></div></article>
        <article><div><h3>AI 数据保护</h3><small>查看模型可见内容，管理个人脱敏词。</small></div><MaskingRules :disabled="!!busy" @unauthorized="emit('unauthorized',$event)"/></article>
        <McpTokens v-if="grants.user.role!=='OPERATOR'||grants.publishers.length" :subjects="grants.publishers"
          @unauthorized="emit('unauthorized',$event)"/>
        <form v-if="grants.local" class="password" @submit.prevent="change">
          <h3>修改密码</h3>
          <label>当前密码<input type="password" v-model="password.currentPassword" autocomplete="current-password" required></label>
          <label>新密码<input type="password" v-model="password.newPassword" autocomplete="new-password" required minlength="8" placeholder="至少 8 个字符"></label>
          <label>确认新密码<input type="password" v-model="password.confirm" autocomplete="new-password" required minlength="8"></label>
          <button class="primary" :disabled="!!busy">修改密码</button>
        </form>
        <p v-else>请在企业登录系统修改密码。</p>
      </div>
    </div>
  </div>
  <dialog ref="dialog" @close="close" :aria-label="title">
    <form v-if="tab==='subjects'||draft.role||draft.provider||draft.dateFormat" @submit.prevent="save(draft)">
      <h2>{{title}}</h2>
      <template v-if="tab==='subjects'">
        <label>主体编码<input required pattern="[A-Z0-9_\-]{1,32}" maxlength="32" placeholder="大写字母、数字、横线或下划线" v-model.trim="draft.code"></label>
        <label>主体名称<input required maxlength="100" v-model.trim="draft.name"></label>
      </template>
      <template v-if="tab==='models'">
        <div class="tools"><button v-for="p in presets" :key="p[0]" type="button" @click="preset(p)">{{p[0]}}</button></div>
        <label>接口类型<select v-model="draft.provider" @change="draft.limits=modelLimits(draft.provider)"><option value="OPENAI_COMPAT">OpenAI 兼容 API</option><option value="OLLAMA">本机 Ollama</option></select></label>
        <label>显示名称<input v-model.trim="draft.name" required maxlength="80"></label>
        <label>API Base URL<input type="url" v-model.trim="draft.baseUrl" required maxlength="512" placeholder="https://example.com/v1" @input="tags=[]"></label>
        <label>模型名称 (Model ID)<input v-model.trim="draft.modelName" required maxlength="128"></label>
        <div class="tools" v-if="draft.provider==='OLLAMA'">
          <button type="button" :disabled="!!busy" @click="readTags">读取本地模型</button>
          <select v-if="tags.length" aria-label="本地模型" @change="draft.modelName=$event.target.value"><option value="">选择已安装模型</option><option v-for="t in tags" :key="t">{{t}}</option></select>
        </div>
        <div class="tools"><label><input type="checkbox" v-model="draft.allowSampleRows">允许读取脱敏样本行（最多 15 行，建议仅本机或私有化模型开启）</label></div>
        <small v-if="draft.allowSampleRows">原表网格每次最多展示 25 行。仅匹配脱敏规则的内容会被替换。</small>
        <details v-if="draft.limits" class="limits">
          <summary>高级参数 · Token 预算与恢复</summary>
          <div class="field-grid">
            <label>上下文上限<input type="number" required min="4096" max="1000000" v-model.number="draft.limits.contextTokens"></label>
            <label>单次输出上限<input type="number" required min="256" :max="Math.min(131072,draft.limits.contextTokens-1)" v-model.number="draft.limits.outputTokens"></label>
            <label>任务总预算<input type="number" required :min="draft.limits.outputTokens" max="1000000" v-model.number="draft.limits.taskTokens"></label>
            <label>超时（秒）<input type="number" required min="15" max="1800" v-model.number="draft.limits.timeoutSeconds"></label>
            <label>工具对话轮数<input type="number" required min="1" max="60" v-model.number="draft.limits.maxRounds"></label>
          </div>
          <small>上下文含输入和输出，请按模型能力填写，最多 100 万。任务预算累计各阶段与重试用量，缺少用量时按估算值计算。</small>
          <div class="tools">
            <label><input type="checkbox" v-model="draft.limits.autoContext">按剩余上下文缩减输出</label>
            <label><input type="checkbox" v-model="draft.limits.retryTruncated">截断后重试当前阶段</label>
            <label><input type="checkbox" v-model="draft.limits.staged">大模板按工作表生成标注</label>
          </div>
        </details>
        <label>API Key<input type="password" autocomplete="new-password" v-model="draft.apiKey" :disabled="draft.clearApiKey" maxlength="512" :placeholder="draft.hasApiKey?'留空则保持原 Key 不变':'无需认证可留空'"></label>
        <div class="tools">
          <label v-if="draft.hasApiKey"><input type="checkbox" v-model="draft.clearApiKey">清除原 Key</label>
          <label><input type="checkbox" v-model="draft.enabled">启用</label>
          <label><input type="checkbox" v-model="draft.isDefault" :disabled="!draft.enabled">设为默认模型</label>
        </div>
      </template>
      <template v-if="tab==='serials'">
        <div class="sample">下一个流水号 <code>{{preview(draft)}}</code></div>
        <div class="field-grid">
          <label>规则编码<input v-model.trim="draft.code" required pattern="[A-Z0-9_\-]{2,40}" :readonly="!!draft.id" placeholder="例如 ORDER_NO"></label>
          <label>规则名称<input v-model.trim="draft.name" required maxlength="80"></label>
          <label>前缀<input v-model="draft.prefix" maxlength="40"></label>
          <label>日期格式<select v-model="draft.dateFormat"><option value="NONE">无</option><option>YYYY</option><option>YYYYMM</option><option>YYYYMMDD</option></select></label>
          <label>分隔符<input v-model="draft.separator" maxlength="8"></label>
          <label>补零位数<input type="number" v-model.number="draft.padWidth" min="1" max="12" required></label>
          <label>起始号<input type="number" v-model.number="draft.rangeStart" min="1" required></label>
          <label>截止号<input type="number" v-model.number="draft.rangeEnd" :min="draft.rangeStart" required></label>
          <label>重置周期<select v-model="draft.resetCycle"><option v-for="(label,key) in cycles" :key="key" :value="key">{{label}}</option></select></label>
          <label>当前值<input type="number" v-model.number="draft.currentValue" min="0" :max="draft.rangeEnd" required></label>
        </div>
        <small>当前值为上次已用号码。填 0 从起始号重新取号，调低可能产生重复号码。</small>
      </template>
      <template v-if="tab==='users'">
        <label>用户名<input v-model.trim="draft.username" autocomplete="off" required :readonly="!!draft.id" pattern="[a-zA-Z0-9._\-]{2,40}"></label>
        <template v-if="!reset">
          <label>显示姓名<input v-model.trim="draft.displayName" required maxlength="80"></label>
          <label>角色<select v-model="draft.role"><option value="ADMIN">管理员</option><option value="DESIGNER">模板设计者</option><option value="OPERATOR">普通使用员</option></select></label>
          <small v-if="draft.role==='ADMIN'">管理员可访问全部主体</small>
          <template v-else>
            <label>数据主体<select v-model="draft.allSubjects"><option :value="true">全部主体</option><option :value="false">指定主体</option></select></label>
            <div class="tools" v-if="!draft.allSubjects">
              <label v-for="s in subjects" :key="s.id"><input type="checkbox" v-model="draft.subjectCodes" :value="s.code">{{s.name}} ({{s.code}})</label>
            </div>
          </template>
        </template>
        <label v-if="!draft.id||reset">{{reset?'新密码':'初始密码'}}<input type="password" v-model="draft.password" autocomplete="new-password" required minlength="8" placeholder="至少 8 个字符"></label>
      </template>
      <p v-if="error" role="alert">{{error}}</p>
      <footer><button type="button" @click="dialog.close()">取消</button><button class="primary" :disabled="!!busy">保存</button></footer>
    </form>
  </dialog>
</section>
</template>
<style scoped>
.limits{padding:12px;background:var(--soft);border-radius:8px}
.limits summary{font-weight:600;cursor:pointer}
.limits .field-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px;margin:12px 0}
.limits small{display:block;color:var(--secondary);line-height:1.6;margin-bottom:10px}
.limits .tools{flex-wrap:wrap}
.limits input[type=checkbox]{width:auto}
.stats{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px;margin:18px 0 28px}
.stats div{background:#f5f9f7;border-radius:9px;padding:16px;display:grid;align-content:space-between;gap:10px}
.stats dt,.storage p{color:var(--secondary)}
.stats dd{font-size:19px;font-weight:600;overflow-wrap:anywhere}
.stats div:last-child dd{font-size:15px;line-height:1.9}
.storage form{border-top:1px solid #e1e9e5;gap:12px;padding-top:10px}
.storage h3{margin-bottom:0}
.storage label{display:flex;align-items:center;gap:8px;margin-top:8px;flex-wrap:wrap;color:inherit}
.storage input{width:80px}
.storage button{justify-self:start;margin-top:4px}
@media(max-width:980px){.stats{grid-template-columns:repeat(2,minmax(0,1fr))}.stats div{padding:12px}.stats dd{font-size:17px}}
.settings{display:flex;flex-direction:column}
.layout{flex:1;display:grid;grid-template-columns:170px minmax(0,1fr);gap:28px}
aside,.content{min-width:0}
aside{display:flex;flex-direction:column;gap:5px;border-right:1px solid #e1e9e5;padding-right:18px}
aside button{border:0;text-align:left;color:var(--secondary)}
aside button[aria-pressed=true]{background:var(--soft);color:var(--green);font-weight:600}
.content .section-head{margin-bottom:14px}
article{display:flex;align-items:center;justify-content:space-between;gap:16px;padding:20px 4px;border-top:1px solid #e1e9e5;flex-wrap:wrap}
article>div{min-width:0;overflow-wrap:anywhere}
article b{font-size:14px}
article p{color:var(--secondary);margin:6px 0}
progress{width:min(310px,100%);height:7px;accent-color:var(--green)}
form,label{display:grid;gap:5px;min-width:0}
form{gap:14px}
label{color:var(--secondary)}
.tools label{display:flex;align-items:center}
.password{max-width:350px}
.password button{justify-self:start}
.sample{background:var(--soft);padding:12px;border-radius:7px}
table{min-width:740px}
@media(max-width:760px){
  .layout{display:block}
  aside{flex-direction:row;border:0;flex-wrap:wrap;margin-bottom:18px;padding:0}
  aside button{padding:0 6px;font-size:12px}
  .content .section-head{flex-direction:row;align-items:center}
  .field-grid{grid-template-columns:repeat(2,minmax(0,1fr));gap:10px}
}
</style>
