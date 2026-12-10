<script setup>
import CustomSelect from './CustomSelect.vue'
import { ref } from 'vue'
import { api } from './api.js'
import { JXLS, templateRequest } from './templateProtocol.js'
const props = defineProps({ profileId:{type:[Number,String],required:true}, adapter:{type:Object,default:()=>api}, locked:Boolean, mode:{type:String,default:'ANCHOR_V1'} })
const rows=ref(3)
const emit=defineEmits(['state','unauthorized'])
const file=ref(null), report=ref(null), error=ref(''), busy=ref(''), downloaded=ref(false), drag=ref(false), input=ref(null)
function notify(){emit('state',{file:file.value,valid:report.value?.valid===true,busy:!!busy.value,mode:props.mode})}
function form(preview=false){return templateRequest(props.profileId,file.value,props.mode,preview&&props.mode===JXLS?rows.value:undefined)}
async function standard(){if(busy.value||props.locked)return;busy.value='standard';error.value='';notify();try{await props.adapter.standardTemplate(props.profileId)}catch(e){failed(e)}finally{busy.value='';notify()}}
function failed(e){error.value=e.message || '操作未完成'; if(e.status===401)emit('unauthorized',error.value)}
async function selectFile(value){
 if(busy.value||props.locked)return
 file.value=value; report.value=null; downloaded.value=false;error.value='';notify()
 if(!value)return
 if(!/\.xlsx$/i.test(value.name)||!value.size||value.size>5*1024*1024){error.value='请选择非空的 .xlsx 母版（最大 5 MiB）。';return}
 busy.value='check';notify();try{report.value=await props.adapter.validateTemplate(form())}catch(e){failed(e)}finally{busy.value='';notify()}
}
function drop(event){drag.value=false; if(event.dataTransfer.files.length===1)selectFile(event.dataTransfer.files[0]);else if(!busy.value&&!props.locked){selectFile(null);error.value='每次请选择一份母版。'}}
async function preview(){if(busy.value||props.locked||!report.value?.valid)return;busy.value='preview';notify();error.value='';try{await props.adapter.previewTemplate(form(true));downloaded.value=true}catch(e){failed(e)}finally{busy.value='';notify()}}
defineExpose({selectFile})
</script>
<template>
<section class="review" aria-label="母版核对">
<header><h2>Excel 母版与校验</h2><button v-if="mode===JXLS" type="button" :disabled="!!busy||locked" @click="standard">下载 JXLS 标准母版</button></header>
<div class="drop" :class="{over:drag}" @dragover.prevent="drag=true" @dragleave="drag=false" @drop.prevent="drop"><label class="stretch" for="review-upload"><svg class="upload-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" aria-hidden="true"><path d="M12 16V3m-5 5 5-5 5 5M4 15v5h16v-5"/></svg><strong>{{ file?.name || '将 Excel 母版拖到这里，或点击选择' }}</strong></label><p>.xlsx · 最大 5 MiB · 内测环境请勿上传真实客户文件</p><input ref="input" id="review-upload" class="sr-file" :disabled="!!busy||locked" type="file" accept=".xlsx" aria-label="选择合成母版" @change="selectFile($event.target.files[0]); $event.target.value=''"/><button class="text-link" v-if="file" type="button" :disabled="!!busy||locked" @click="selectFile(null)">移除</button></div>
<p v-if="busy==='check'" role="status">正在校验母版…</p><p v-if="error" role="alert" class="bad">{{error}}</p>
<section v-if="report" aria-live="polite"><h3 :class="report.valid?'ok':'bad'">{{report.valid?'字段校验通过':'请修正母版后重新选择'}}</h3><p>工作表：{{report.sheets.join('、')}} · 识别 {{report.hits.length}} 处字段</p><ul v-if="!report.valid"><li v-for="key in report.missing" :key="key">缺少必填字段：{{key}}</li><li v-for="(text,i) in report.errors" :key="i">{{text}}</li></ul><details><summary>查看字段与单元格位置</summary><ul><li v-for="(hit,i) in report.hits" :key="i"><code>{{hit.cell}}</code> — {{hit.key}}</li></ul></details></section>
<details v-if="report?.commands?.length"><summary>查看区域与批注</summary><ul><li v-for="(item,i) in report.commands" :key="i">{{item.cell}} — {{item.key}}</li></ul></details>
<footer><label v-if="mode===JXLS">样张明细行数 <CustomSelect label="样张明细行数" :model-value="rows" :disabled="!!busy||locked" :options="[0,1,3].map(value=>({value,label:String(value)}))" @update:model-value="rows=$event;downloaded=false"/></label> <button type="button" class="secondary" :disabled="!report?.valid||!!busy||locked" @click="preview">{{busy==='preview'?'正在准备…':'下载预览样张 (.xlsx)'}}</button><p role="status">{{downloaded?'已发起下载，请在 Excel 中核对打印区域、Logo 和合计行。':'校验和下载不会发布方案，也不会创建批次。'}}</p></footer></section>
</template>
<style scoped>
.review code{font-size:12px}.review footer{display:flex;gap:10px;align-items:center;flex-wrap:wrap}.review .drop p{color:var(--muted);font-size:12px}
</style>
