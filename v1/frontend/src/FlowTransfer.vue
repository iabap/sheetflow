<script setup>
import {transfer} from './flowUploads.js'
</script>
<template>
  <div v-if="transfer" class="transfer" role="status">
    <span>{{transfer.label}}</span>
    <template v-if="transfer.percent!=null">
      <progress :value="transfer.percent" max="100" aria-label="文件上传进度"/>
      <b>{{transfer.percent}}%</b>
    </template>
  </div>
</template>
<style scoped>
.transfer{display:flex;align-items:center;gap:10px;flex-wrap:wrap;padding:9px 16px;background:#f2faf6;color:var(--green);font-size:13px}
.transfer span{overflow-wrap:anywhere}
progress{flex:1;min-width:60px;max-width:220px;height:7px;accent-color:var(--green)}
</style>
