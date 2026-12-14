<script setup>
import CustomSelect from './CustomSelect.vue'
import { computed, ref } from 'vue'
import WorkbookPreview from './WorkbookPreview.vue'
import { api } from './api.js'
import { templateRequest } from './templateProtocol.js'
const props = defineProps({ profileId:{type:[Number,String],required:true}, adapter:{type:Object,default:()=>api}, locked:Boolean, published:Boolean, historical:Boolean })
const file=ref(null), report=ref(null), error=ref(''), busy=ref(''), downloaded=ref(false), drag=ref(false), input=ref(null)
const rows=ref(3), showStandard=ref(!props.published)
const published=computed(()=>!file.value && props.published && !showStandard.value)
const demo=computed(()=>!file.value && !published.value)
const pending=ref(false)
const visible=computed(()=>!file.value || !!report.value)
function updatePending(value){pending.value=value;notify()}
async function importLayout(){
 if(busy.value || props.locked || pending.value || !file.value)return
 busy.value='import';error.value='';notify()
 try {
   const copy=await props.adapter.importLayout(form())
   const validation=await props.adapter.validateTemplate(templateRequest(props.profileId,copy))
   file.value=copy
   report.value=validation
 }catch(e){failed(e)}finally{busy.value='';notify()}
}
async function applyEdits(edits){
 if(busy.value || props.locked)return
 busy.value='edit'; error.value=''; notify()
 try{
   const body=form()
   if(published.value) body.set('published','true')
   const draft=await props.adapter.editTemplate(body,edits)
   const validation=await props.adapter.validateTemplate(templateRequest(props.profileId,draft))
   file.value=draft
   report.value=validation
   downloaded.value=false
   pending.value=false
 }catch(e){failed(e)}finally{busy.value='';notify()}
}
async function useExample(){
 if(busy.value || props.locked)return
 busy.value='load'; error.value=''; notify()
 let sample
 try {sample=await props.adapter.standardFile(props.profileId)}
 catch(e){failed(e)}
 finally{busy.value='';notify()}
 if(sample) await selectFile(sample)
}
const emit=defineEmits(['state','unauthorized'])
function notify(){emit('state',{file:file.value,valid:report.value?.valid===true,busy:!!busy.value,pending:pending.value})}
function form(preview=false){return templateRequest(props.profileId,file.value,preview?rows.value:undefined)}
async function standard(){if(busy.value||props.locked)return;busy.value='standard';error.value='';notify();try{await props.adapter.standardTemplate(props.profileId)}catch(e){failed(e)}finally{busy.value='';notify()}}
function failed(e){error.value=e.message || '操作未完成'; if(e.status===401)emit('unauthorized',error.value)}
async function selectFile(value){
 if(pending.value||busy.value||props.locked||value===undefined)return
 file.value=value; report.value=null; downloaded.value=false;error.value='';notify()
 if(!value){showStandard.value=!props.published;return}
 if(!/\.xlsx$/i.test(value.name)||!value.size||value.size>5*1024*1024){error.value='请选择非空的 .xlsx 模板（最大 5 MiB）。';return}
 busy.value='check';notify();try{report.value=await props.adapter.validateTemplate(form())}catch(e){failed(e)}finally{busy.value='';notify()}
}
function dragOver(event) {
  if (!pending.value && !busy.value && !props.locked && event.dataTransfer.types.includes('Files')) drag.value=true
}
function drop(event) {
  drag.value=false
  if (pending.value || busy.value || props.locked || !event.dataTransfer.files.length) return
  if (event.dataTransfer.files.length!==1) {error.value='每次请选择一份模板。';return}
  selectFile(event.dataTransfer.files[0])
}
async function preview(){if(busy.value||props.locked||!visible.value)return
 busy.value='preview';notify();error.value=''
 try{
   const body=form(true)
   if(published.value)body.set('published','true')
   await props.adapter.previewTemplate(body)
   downloaded.value=true
 }catch(e){failed(e)}finally{busy.value='';notify()}}
</script>

<template>
<section class="review" aria-label="Excel 模板" :class="{dragging:drag}"
  @dragover.prevent="dragOver" @dragleave="!$event.currentTarget.contains($event.relatedTarget) && (drag=false)" @drop.prevent="drop">
  <header>
    <div>
      <h2>Excel 模板</h2>
      <p v-if="historical">此版本只读。</p>
      <p v-else-if="adapter.editTemplate">可直接在线标注，也可点击上传或拖入 .xlsx 文件（最大 5 MB）。</p>
      <p v-else>离线示例仅供查看，在线标注请进入工作台。</p>
    </div>
    <div class="buttons">
      <button type="button" v-if="props.published && !file" :disabled="!!busy || locked || pending" @click="showStandard=!showStandard;downloaded=false">{{published?'查看标准示例':'返回当前模板'}}</button>
      <button type="button" :disabled="!!busy||locked||pending" @click="standard">下载标准模板</button>
      <button type="button" v-if="demo && props.published" :disabled="!!busy||locked||pending" @click="useExample">使用标准模板</button>
      <button type="button" v-if="!historical" class="upload" :disabled="!!busy||locked||pending" @click="input.click()">
        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="M12 16V3m-5 5 5-5 5 5M4 15v5h16v-5"/></svg>
        {{file?'重新上传':'上传模板'}}
      </button>
      <input ref="input" hidden :disabled="!!busy||locked||pending" type="file" accept=".xlsx" aria-label="选择 Excel 模板" @change="selectFile($event.target.files[0]); $event.target.value=''">
    </div>
  </header>
  <div v-if="file" class="selection">
    <strong>{{file.name}}</strong>
    <span v-if="busy==='check'" role="status">正在校验…</span>
    <span v-else-if="report?.valid" class="ok" role="status">字段校验通过</span>
    <button type="button" v-if="adapter.downloadTemplate" :disabled="!!busy||pending||locked" @click="adapter.downloadTemplate(file)">下载当前模板</button>
    <button type="button" class="text-link" :disabled="!!busy||locked||pending" @click="selectFile(null)">移除</button>
  </div>
  <p v-if="error" role="alert" class="bad">{{error}}</p>
  <div class="layout-import" v-if="adapter.importLayout && !busy && file && !report?.valid && /[.]xlsx$/i.test(file.name) && file.size>0 && file.size<=5*1024*1024">
    <button type="button" :disabled="locked || pending" @click="importLayout">导入版式</button>
    <p>创建副本，保留文字、数值、格式和合并单元格。公式、图片、批注和打印设置会移除，原文件不变。</p>
  </div>
  <section v-if="report && !report.valid" role="alert" class="bad">
    <h3>请在下方标注模板，校验通过后即可预览和发布</h3>
    <ul>
      <li v-for="key in report.missing" :key="key">缺少必填字段：{{({'customer.name':'客户名称','summary.totalBalance':'应收余额合计'})[key] || key}}</li>
      <li v-for="(text,i) in report.errors" :key="i">{{text}}</li>
    </ul>
  </section>
  <p v-if="busy==='import'" role="status">正在提取版式…</p>
  <p v-if="busy==='edit'" role="status">正在应用标注并校验模板…</p>
  <template v-if="visible">
    <footer>
      <strong>在线预览 · {{file?'待发布模板':published?(historical?'历史模板':'当前模板'):props.published||historical?'标准示例':'标准模板'}}</strong>
      <label v-if="!report || report.valid">样张明细行数 <CustomSelect label="样张明细行数" :model-value="rows" :disabled="!!busy||locked||pending" :options="[0,1,3].map(value=>({value,label:String(value)}))" @update:model-value="rows=$event;downloaded=false"/></label>
      <button v-if="!report || report.valid" type="button" :disabled="!!busy||locked||pending" @click="preview">{{busy==='preview'?'正在准备…':'下载预览样张 (.xlsx)'}}</button>
    </footer>
    <WorkbookPreview :invalid="report?.valid===false" :locked="locked || !!busy" @pending="updatePending" @apply="applyEdits" :profile-id="profileId" :adapter="adapter" :file="file" :rows="rows" :published="published" :standard="demo" @unauthorized="emit('unauthorized',$event)"/>
    <p role="status" v-if="downloaded">已发起下载，请在 Excel 中核对图片、合计和打印区域。</p>
  </template>
  <details v-if="report">
    <summary>查看校验详情 · {{report.sheets.length}} 张工作表，{{report.hits.length}} 处字段</summary>
    <ul><li v-for="(hit,i) in report.hits" :key="i"><code>{{hit.cell}}</code> — {{hit.key}}</li></ul>
    <ul><li v-for="(item,i) in report.commands" :key="i">{{item.cell}} — {{item.key}}</li></ul>
  </details>
  <details class="guide">
    <summary>如何制作自己的模板</summary>
    <p>在工作台点击「在线标注」，选择单元格，从「填入字段」中选择客户名称、截止日期或金额等字段。地址、联系人等固定文字可直接编辑。</p>
    <p>已有普通 Excel 文件可以先上传。若文件含不支持的公式或打印设置，可点击「导入版式」生成副本后重新标注。</p>
    <p>明细表只需设计一行，在首格选择「合同明细行」或「往来明细行」并填写结束位置。点击「应用标注」，切换到「填充样张」核对，再发布新版本。</p>
  </details>
</section>
</template>
<style scoped>
.review{position:relative}
.review.dragging:after{content:'松开以上传模板';position:absolute;inset:4px 0 0;z-index:3;pointer-events:none;display:grid;justify-items:center;align-items:start;padding-top:44px;background:#f0f7ffec;color:#1655aa;border:2px dashed #2563eb;border-radius:8px;font-size:16px;font-weight:600}
.review code{font-size:12px}
.review header,.buttons,.review footer,.selection{display:flex;gap:10px;align-items:center;flex-wrap:wrap}
.review .upload{display:inline-flex;align-items:center;gap:6px}
.review footer strong{margin-right:auto}
.selection{margin-top:12px;background:var(--bg-subtle);border-radius:6px;padding:8px 12px}
.selection strong{overflow-wrap:anywhere}
.selection strong{margin-right:auto}
.layout-import{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin:12px 0}
.review .bad{color:var(--block)}
.review .ok{color:#116443}
.review details{margin-top:14px}
.review summary{cursor:pointer;font-weight:500}
.guide p{margin-top:6px;color:var(--secondary);font-size:13px}
</style>
