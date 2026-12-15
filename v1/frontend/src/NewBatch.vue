<script setup>
import {computed,inject,onMounted,ref,watch} from 'vue'
import {api} from './api.js'
import {columnGroups} from './columns.js'
import {useApiActions} from './useApiActions.js'
import BatchReport from './BatchReport.vue'
import BatchActions from './BatchActions.vue'
const props=defineProps({grants:Object}),emit=defineEmits(['unauthorized']),{busy,error,run}=useApiActions(emit)
const profiles=ref([]),id=ref(''),cutoff=ref(''),remark=ref(''),slots=ref({}),adhoc=ref({}),batch=ref(null),over=ref(''),showMap=ref(false)
const profile=computed(()=>profiles.value.find(p=>p.id===id.value)), kinds=['ar','ledger'], fields=columnGroups.flatMap(g=>g.fields), label=k=>fields.find(([key])=>key===k)?.[1]||k
const unresolved=computed(()=>kinds.flatMap(k=>slots.value[k]?.meta.missing||[]).filter(key=>!adhoc.value[key]))
watch(id,()=>{slots.value={};adhoc.value={};batch.value=null;showMap.value=false;if(profile.value)localStorage.setItem('sheetflow.lastSubject',profile.value.subjectCode)})
watch([cutoff,remark,adhoc],()=>batch.value=null,{deep:true})
const transfer=inject('batchTransfer')
onMounted(()=>run('load',async()=>{
  const packet=transfer.take()
  profiles.value=(await api.profiles()).filter(p=>p.active&&props.grants.operators.includes(p.subjectCode))
  const preferred=packet?.code||localStorage.getItem('sheetflow.lastSubject')||localStorage.getItem('xzf.lastSubject')
  const active=profiles.value.find(p=>p.subjectCode===preferred)
  id.value=(active||profiles.value[0])?.id||''
  if(!packet)return
  if(!active)throw Error('没有该主体的批次操作权限，或主体已经停用')
  const imported={}
  for(const k of kinds){
    const file=packet[k]
    imported[k]={file,meta:await api.inspect(id.value,k,file)}
  }
  slots.value=imported
  showMap.value=!!unresolved.value.length
  remark.value=packet.remark.slice(0,240)
}))
function clear(k){delete slots.value[k];for(const key of Object.keys(adhoc.value))if(key.startsWith(k+'.'))delete adhoc.value[key];batch.value=null}
function take(list,kind){over.value='';if(!list.length)return;return run('inspect',async()=>{if(!profile.value)throw Error('请先选择有操作权限的主体');if(list.length>2)throw Error('一次最多放入两份工作簿');const next={};for(const f of list){if(!/\.xlsx$/i.test(f.name)||!f.size)throw Error('请选择非空的 .xlsx 文件');const meta=await api.inspect(id.value,list.length===2?'auto':kind,f);if(next[meta.kind])throw Error('两份文件识别为同类，请分别放入对应槽位');next[meta.kind]={file:f,meta}}for(const [k,value] of Object.entries(next)){clear(k);slots.value[k]=value}if(unresolved.value.length)showMap.value=true})}
function preview(){return run('preview',async()=>{batch.value=null;if(!cutoff.value||!slots.value.ar||!slots.value.ledger||unresolved.value.length)throw Error('请先补齐日期、两份文件及缺失表头');const b=new FormData();b.append('profileId',id.value);b.append('cutoff',cutoff.value);b.append('remark',remark.value);b.append('adHocColumnMapping',JSON.stringify(adhoc.value));for(const k of kinds)b.append(k,slots.value[k].file);try{batch.value=await api.preview(b)}catch(e){if(e.sample&&slots.value[e.sample.kind]){slots.value[e.sample.kind].meta=e.sample;showMap.value=true}throw e}})}
</script>
<template><section class="panel"><header class="section-head"><h1>新建批次</h1><ol class="stepper"><li v-for="(step,i) in ['选择主体与底稿','核对预检报告','确认生成']" :key="step" :aria-current="i===(batch?(batch.status==='GENERATED'?2:1):0)?'step':undefined"><b>{{i+1}}</b>{{step}}</li></ol></header><p v-if="error" role="alert" class="inline-error">{{error}}</p><div :inert="!!busy"><div class="params"><label>发函主体 <select v-model="id" :disabled="!!busy||profiles.length<=1"><option v-for="p in profiles" :value="p.id" :key="p.id">{{p.subjectCode}} · {{p.subjectName}} · v{{p.version}}</option></select></label><label>截止日期 <input type="date" v-model="cutoff"></label><label>批次备注 <input v-model="remark" maxlength="240" placeholder="如：10 月合成底稿初版"></label></div><p class="hint">截止日用于函面展示，不裁切流水。可一次拖入两份文件，按表头识别，不按文件名猜测。</p>
<div class="field-grid"><div v-for="k in kinds" :key="k" class="file-slot" :class="{over:over===k}" @dragover.prevent="over=k" @dragleave="over=''" @drop.prevent="take(Array.from($event.dataTransfer.files),k)"><input class="sr-file" :id="'upload-'+k" type="file" multiple accept=".xlsx" :disabled="!!busy" :aria-label="k==='ar'?'选择底稿':'选择客户明细账'" @change="take(Array.from($event.target.files),k);$event.target.value=''"/><label class="stretch" :for="'upload-'+k"><svg class="upload-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" aria-hidden="true"><path :d="slots[k]?'M5 3h9l5 5v13H5z M14 3v6h5':'M12 16V3m-5 5 5-5 5 5M4 15v5h16v-5'"/></svg><strong>{{k==='ar'?'应收账款余额底稿':'FBL5N 客户明细账'}}</strong></label><p v-if="slots[k]" :title="slots[k].file.name">{{slots[k].file.name}} · {{Math.ceil(slots[k].file.size/1024)}} KiB · {{slots[k].meta.sheet}} · 表头下 {{slots[k].meta.rows}} 行 · 替换 <button class="text-link" @click="clear(k)">移除</button></p><small v-else>点击选择或拖入 .xlsx 文件，支持双文件自动识别</small><button class="text-link sample-link" @click="run('sample',()=>api.sample(k))">下载合成样例</button></div></div>
<details v-if="Object.keys(slots).length" :open="showMap"><summary>本批次表头纠偏 {{unresolved.length?`（缺 ${unresolved.length} 项）`:''}}</summary><p>只覆盖本次底稿，锁定方案不会改变。</p><template v-for="k in kinds" :key="k"><div v-if="slots[k]" class="mapping-grid"><label v-for="[key] in fields.filter(([key])=>key.startsWith(k+'.'))" :key="key">{{label(key)}} <select :value="adhoc[key]||''" @change="$event.target.value?adhoc[key]=$event.target.value:delete adhoc[key]"><option value="">{{slots[k].meta.matched[key]||'请选择实际列名'}}</option><option v-for="h in [...new Set(slots[k].meta.headers)]" :key="h">{{h}}</option></select></label></div></template></details>
<div class="action-row"><button class="action-link" :disabled="!slots.ar||!slots.ledger||!cutoff||!!unresolved.length" @click="preview">上传并执行预检</button></div></div><p v-if="busy" role="status">正在处理，请稍候…</p></section>
<BatchReport v-if="batch" :key="batch.id" :batch="batch"><template #actions><BatchActions :batch="batch" @updated="batch=$event" @unauthorized="emit('unauthorized',$event)"/></template></BatchReport></template>
