<script setup>
import CustomSelect from './CustomSelect.vue'
import { onMounted, ref } from 'vue'
import {money} from './report.js'
import { api } from './api.js'
import { useApiActions } from './useApiActions.js'
import BatchReport from './BatchReport.vue'
import BatchActions from './BatchActions.vue'

const emit = defineEmits(['unauthorized'])
const { busy, error, run } = useApiActions(emit)
const props=defineProps({grants:Object}),filters=ref({subject:'',status:'',keyword:''})
const rows = ref([])
const detail = ref(null)
const appliedStatus = ref('')
function refresh() {
  return run('history', async () => {
    const query = { ...filters.value }
    detail.value = null
    rows.value = await api.batches(query)
    appliedStatus.value = query.status
  })
}
function view(id) {
  return run('detail', async () => { detail.value = await api.batch(id) })
}
function update(batch) {
  if (detail.value?.id === batch.id) detail.value = batch
  if (appliedStatus.value && appliedStatus.value !== batch.status) {
    rows.value = rows.value.filter(row => row.id !== batch.id)
  } else {
    rows.value = rows.value.map(row => row.id === batch.id ? { ...row, status: batch.status } : row)
  }
}
function date(value) {
  if (value == null || value === '') return '—'
  const parsed = new Date(value)
  if (!Number.isFinite(parsed.getTime())) return value
  const pad=n=>String(n).padStart(2,'0')
  return parsed.getFullYear()+'-'+pad(parsed.getMonth()+1)+'-'+pad(parsed.getDate())+' '+pad(parsed.getHours())+':'+pad(parsed.getMinutes())
}
onMounted(refresh)
</script>

<template>
  <section class="panel" aria-labelledby="history-title">
    <div class="section-head">
      <div><h1 id="history-title">批次记录</h1><p>查看历史批次的锁定方案版本、校验报告及生成状态。</p></div>
      <el-button :disabled="!!busy" :loading="busy === 'history'" @click="refresh">刷新批次</el-button>
    </div>
    <el-alert v-if="error" type="error" :closable="false" :title="error" show-icon />
    <form class="toolbar" @submit.prevent="refresh"><label>主体 <CustomSelect label="主体" v-model="filters.subject" :options="[{value:'',label:'全部主体'},...props.grants.operators.map(value=>({value,label:value}))]"/></label><label>状态 <CustomSelect label="状态" v-model="filters.status" :options="[{value:'',label:'全部状态'},{value:'PREVIEW',label:'已预检'},{value:'GENERATED',label:'已生成'}]"/></label><label>关键字 <input class="search-box" v-model="filters.keyword" maxlength="240" placeholder="业务批次号或备注"></label><button :disabled="!!busy">查询</button><small>共 {{rows.length}} 条（最近 100 条）</small></form>
    <div class="table-scroll"><el-table class="history-table" :data="rows" :empty-text="busy === 'history' ? '正在加载批次…' : '暂无批次'" max-height="540" row-key="id">
      <el-table-column label="批次号 / 备注" min-width="155"><template #default="{row}"><strong>{{row.businessNo||'旧版批次（无业务号）'}}</strong><br>{{row.remark}}</template></el-table-column>
      <el-table-column prop="subjectName" label="发函主体" min-width="204" show-overflow-tooltip />
      <el-table-column prop="cutoff" label="截止日期" min-width="92" />
      <el-table-column label="版本" width="53"><template #default="{row}"><span class="version-badge">v{{row.version}}</span></template></el-table-column>
      <el-table-column label="可生成 / 全部" align="right" min-width="85"><template #default="{row}">{{row.letterCount==null?'见锁定报告':row.eligibleCount+' / '+row.letterCount}}</template></el-table-column>
      <el-table-column label="可生成金额" min-width="100" align="right"><template #default="{row}">{{money(row.eligibleAmount)}}</template></el-table-column>
      <el-table-column label="状态" min-width="66">
        <template #default="{ row }">
          <span v-if="row.status === 'GENERATED'" class="status pass">已生成</span>
          <span v-else-if="row.status === 'PREVIEW'" class="status">已预检</span>
          <span v-else class="status warn">{{ row.status || '未知' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作人 / 创建时间" min-width="145"><template #default="{row}"><span :title="row.createdBy">{{row.createdBy?.replace(/^local:/,'')||'—'}}</span><br><time :datetime="row.createdAt">{{date(row.createdAt)}}</time></template></el-table-column>
      <el-table-column label="操作" width="94" fixed="right"><template #default="{ row }"><el-button type="primary" link :disabled="!!busy" :aria-label="`查看批次 ${row.id}`" @click="view(row.id)">报告</el-button><el-button v-if="row.status==='GENERATED'" link :disabled="!!busy" @click="run('zip',()=>api.download(row.id))">ZIP</el-button></template></el-table-column>
      <template #empty><div class="empty-state"><svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor"><path d="M4 3h16v18H4z M7 8h10 M7 12h7"/></svg><span>{{busy==='history'?'正在加载批次…':'暂无批次记录'}}</span><a v-if="!busy" href="#new">去新建批次</a></div></template>
    </el-table></div>
    <p v-if="busy === 'detail'" role="status" class="hint">正在加载批次详情…</p>
  </section>
  <section v-if="detail" class="panel detail-panel">
    <header class="detail-head">
      <div class="detail-id"><h2>批次详情 · {{detail.businessNo || '旧版记录'}}</h2><details><summary>技术标识</summary><code>{{detail.id}}</code></details></div>
      <div class="detail-tools"><BatchActions history :key="detail.id" :batch="detail" @updated="update" @unauthorized="emit('unauthorized',$event)"/><button type="button" class="detail-close" @click="detail=null" aria-label="关闭详情" title="关闭详情">×</button></div>
    </header>
    <p class="hint">本批次锁定方案 v{{detail.version}}；已生成的批次保留原 ZIP。原始底稿不长期留存，修改后请新建批次。</p>
    <BatchReport :key="detail.id" :batch="detail"/>
  </section>
</template>
