<script setup>
import FlowJob from './FlowJob.vue'
import {activeJob,pollWhile} from './flowJobs.js'
import {computed,onMounted,ref,reactive,watch,onBeforeUnmount} from 'vue'
import {api} from './api.js'
import {timestamp,pageInfo} from './platform.js'
defineProps({grants:Object})
const emit=defineEmits(['unauthorized'])
const filters=reactive({q:'',mode:'',mine:false,from:'',to:'',size:20})
const page=ref(0),total=ref(0),totalPages=ref(0)
const paging=computed(()=>pageInfo(page.value,totalPages.value,total.value))
const rows=ref([]),selected=ref(null),dialog=ref(),error=ref(''),loading=ref(false)
let timer,version=0
function fail(e){if(e.status===401)emit('unauthorized',e.message);else error.value=e.message}
async function refresh(target=page.value){
  clearTimeout(timer)
  const current=++version
  loading.value=true;error.value=''
  try{
    const data=await api.runs({...filters,page:target})
    if(current!==version)return
    if(data.page>0&&data.page>=data.totalPages)return refresh(Math.max(0,data.totalPages-1))
    rows.value=data.items;total.value=data.total;page.value=data.page;totalPages.value=data.totalPages
  }
  catch(e){if(current===version)fail(e)}
  finally{if(current===version)loading.value=false}
}
watch(filters,()=>{
  version++;page.value=0;loading.value=true;clearTimeout(timer)
  timer=setTimeout(refresh,220)
})
const jobs=ref([])
let stop,closed=false
function updateJobs(list){
  const active=list.filter(activeJob)
  if(jobs.value.some(job=>!active.some(next=>next.id===job.id)))refresh()
  jobs.value=active
  return active.length>0
}
async function cancel(id){
  try{await api.flowJobCancel(id)}catch(e){fail(e)}
}
onBeforeUnmount(()=>{closed=true;version++;clearTimeout(timer);stop?.()})
onMounted(async()=>{
  try{
    const list=await api.flowJobs()
    if(!closed&&updateJobs(list))stop=pollWhile(api.flowJobs,updateJobs,fail)
  }catch(e){if(!closed){refresh();fail(e)}return}
  if(!closed)refresh()
})
function details(row){selected.value=row;dialog.value.showModal()}
function download(row){api.archive(row).catch(fail)}
const origin=r=>r.runMode==='RUNNER'?'模板运行':'设计台'
</script>
<template>
<section class="panel platform">
  <header class="section-head"><h1>运行记录</h1><small>共 {{total}} 条导出记录</small></header>
  <section v-if="jobs.length" class="active-jobs">
    <h2>进行中的导出任务</h2>
    <FlowJob v-for="job in jobs" :key="job.id" :job="job" history @cancel="cancel(job.id)"/>
  </section>
  <form class="toolbar" @submit.prevent="refresh()">
    <input class="search-box" type="search" aria-label="搜索记录" placeholder="搜索模板名称、文件名或流水号" v-model="filters.q">
    <select aria-label="来源" v-model="filters.mode"><option value="">全部来源</option><option value="RUNNER">使用模板</option><option value="STUDIO">设计台导出</option></select>
    <select v-if="grants.isAdmin" aria-label="查看范围" v-model="filters.mine"><option :value="false">全部用户</option><option :value="true">仅看我的</option></select>
    <label>开始日期<input type="date" v-model="filters.from" :max="filters.to"></label>
    <label>结束日期<input type="date" v-model="filters.to" :min="filters.from"></label>
    <button class="refresh" :disabled="loading">刷新</button>
  </form>
  <p role="alert" v-if="error">{{error}}</p>
  <div class="table-scroll">
    <table aria-label="运行记录"><thead><tr><th>导出时间</th><th>模板与版本</th><th>执行人</th><th>来源文件</th><th>输出与份数</th><th>流水号范围</th><th>操作</th></tr></thead>
      <tbody><tr v-for="r in rows" :key="r.id">
        <td><time>{{timestamp(r.createdAt)}}</time></td>
        <td><b>{{r.templateName}}</b> <span class="tag" v-if="r.templateRevision">v{{r.templateRevision}}</span><small>{{origin(r)}}</small></td>
        <td>{{r.createdByName}}</td>
        <td><span class="tag files" :title="r.sourceFiles.join('、')">{{r.sourceFiles[0]}}</span> <small v-if="r.sourceFiles.length>1">共 {{r.sourceFiles.length}} 份</small></td>
        <td>{{r.outputFilename}}<small>{{r.fileCount}} 份 · {{r.outputType}}</small></td>
        <td><code v-if="r.serialRange">{{r.serialRange}}</code><span v-else>—</span></td>
        <td><div class="tools"><button class="link" @click="download(r)">下载</button><button @click="details(r)">详情</button></div></td>
      </tr></tbody>
    </table>
  </div>
  <div v-if="!rows.length&&!error" class="empty-state">{{loading?'正在读取…':'暂无符合条件的导出记录'}}</div>
  <footer class="pagination">
    <span aria-live="polite">{{paging.label}}</span>
    <select aria-label="每页条数" v-model.number="filters.size">
      <option v-for="n in [20,50,100]" :key="n" :value="n">{{n}} 条 / 页</option>
    </select>
    <button :disabled="loading||!paging.prev" @click="refresh(page-1)">上一页</button>
    <button :disabled="loading||!paging.next" @click="refresh(page+1)">下一页</button>
  </footer>
  <dialog ref="dialog" aria-label="运行详情">
    <template v-if="selected">
      <header class="section-head"><h2>运行详情</h2><button @click="dialog.close()">关闭</button></header>
      <h3>{{selected.templateName}} {{selected.templateRevision?'v'+selected.templateRevision:'草稿'}} · {{origin(selected)}}</h3>
      <p>{{selected.createdByName}}（{{selected.createdBy}}） · {{timestamp(selected.createdAt)}}</p>
      <h3>来源文件</h3><p v-for="(name,i) in selected.sourceFiles" :key="i">{{name}}</p>
      <h3>导出文件</h3><p>{{selected.outputFilename}} · {{selected.fileCount}} 份 · {{selected.rowCount}} 行</p>
      <h3>流水号范围</h3><code>{{selected.serialRange||'—'}}</code>
      <footer><button class="primary" @click="download(selected)">下载归档文件</button></footer>
    </template>
  </dialog>
</section>
</template>
<style scoped>
.active-jobs{margin:12px 0}.active-jobs h2{font-size:14px;margin-bottom:8px}
.platform{display:flex;flex-direction:column}
.toolbar{margin-top:0}
.search-box{flex:1 1 200px}
.platform .pagination{flex-wrap:wrap;margin-top:auto;padding-top:18px}
.pagination span{margin-right:auto;color:var(--secondary)}
.pagination :is(select,button){height:32px}
.toolbar label{min-width:0;font-size:12px}
@media(min-width:701px) and (max-width:1000px){
  .toolbar{display:grid;grid-template-columns:1fr 1fr 110px}
  .toolbar:has(select:only-of-type) .search-box{grid-column:span 2}
  .toolbar input[type=date]{flex:1}
  .platform :is(th,td){padding-inline:6px}
  .platform tr>:nth-child(6){display:none}
}
@media(min-width:701px) and (max-width:840px){
  .platform tr>:nth-child(4){display:none}
}
@media(max-width:700px){
  .toolbar{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
  .toolbar .search-box{grid-column:1/-1;width:100%}
  .toolbar .refresh{grid-column:1/-1}
  .toolbar select:only-of-type{grid-column:1/-1}
  .pagination span{flex-basis:100%}
  .platform table,.platform tbody{display:block}
  .platform thead{position:absolute;width:1px;height:1px;clip-path:inset(50%);overflow:hidden}
  .platform tbody tr{display:grid;grid-template-columns:minmax(0,1fr) auto;gap:3px 6px;align-items:center;padding:10px 0;border-top:1px solid #e3ebe7}
  .platform tbody td{border:0;padding:0;min-width:0;max-width:none}
  .platform tbody td:nth-child(2){grid-area:1/1}
  .platform tbody td:first-child{grid-area:2/1}
  .platform tbody td:last-child{grid-area:1/2/3/3}
  .platform tbody td:nth-child(n+3):nth-child(-n+6),.platform tbody td small{display:none}
  .platform .tools{gap:4px}
  .platform time{font-size:11px}
  .toolbar label{flex:1 1 42%;display:grid}
  .toolbar input[type=date]{width:100%}
  .platform .pagination{justify-content:space-between}
}
.files{max-width:142px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;vertical-align:middle}
td:nth-child(2),td:nth-child(5){min-width:145px;max-width:220px}
td:nth-child(6){min-width:150px;width:clamp(150px,60vw - 480px,264px)}
td:nth-child(6) code{word-break:keep-all;text-wrap:balance}
td:nth-child(3){min-width:64px}
td .tools{flex-wrap:nowrap}
</style>
