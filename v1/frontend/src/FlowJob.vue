<script setup>
import {computed} from 'vue'
import {activeJob,downloadUrl,percent} from './flowJobs.js'
const props=defineProps({job:{type:Object,required:true},history:Boolean})
defineEmits(['cancel','dismiss'])
const progress=computed(()=>percent(props.job))
</script>
<template>
<div class="flow-job" role="status" aria-live="polite" :class="{failed:job.status==='FAILED'}">
  <div class="job-detail">
    <div class="job-label">
      <strong>{{history?job.templateName+' · ':''}}{{job.phase}}</strong>
      <span>{{job.errorMessage||job.outputFilename||job.progressMessage}}</span>
      <b v-if="activeJob(job)&&progress!==null">{{progress}}%</b>
    </div>
    <div v-if="activeJob(job)" class="track" role="progressbar" aria-label="导出进度" :aria-valuenow="progress">
      <div :class="{waiting:progress===null}" :style="progress===null?{}:{width:progress+'%'}"></div>
    </div>
  </div>
  <div class="job-tools">
    <button v-if="activeJob(job)" @click="$emit('cancel')">取消任务</button>
    <template v-else>
      <template v-if="job.status==='COMPLETED'">
        <a :href="downloadUrl(job)" :download="job.outputFilename">重新下载</a>
        <a href="#history">查看运行记录</a>
      </template>
      <button class="link" aria-label="关闭导出提示" @click="$emit('dismiss')">关闭</button>
    </template>
  </div>
</div>
</template>
<style scoped>
.flow-job{display:flex;align-items:center;gap:12px 20px;min-height:58px;min-width:0;padding:10px 16px;background:#f2faf6;color:#0f6b48;border-block:1px solid #d6eade;font-size:13px;overflow-wrap:anywhere}
.flow-job.failed{background:#fff6f3;color:#923a28;border-color:#f3d9cc}
.job-detail{flex:1;min-width:0}
.job-label,.job-tools{display:flex;gap:6px 14px;align-items:center;flex-wrap:wrap}
.job-label span{color:var(--secondary)}
.job-label b{margin-left:auto;font-variant-numeric:tabular-nums}
.job-tools a{color:#0f6b48;font-weight:550;text-underline-offset:3px}
.job-tools button{height:30px;font-size:13px}
.track{margin-top:7px;height:4px;border-radius:2px;overflow:hidden;background:#daeae2}
.track div{background:#0f6b48;height:100%;border-radius:inherit;transition:width .3s ease}
.waiting{width:35%;animation:move 1.6s ease-in-out infinite alternate}
@keyframes move{to{transform:translateX(185%)}}
@media(prefers-reduced-motion:reduce){.waiting{animation:none}.track div{transition:none}}
@media(max-width:600px){.flow-job{align-items:stretch;flex-direction:column;gap:6px;padding:10px 12px}.job-tools{justify-content:flex-end}}
</style>
