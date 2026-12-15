<script setup>
import {inject} from 'vue'
const isAdmin=inject('isAdmin',false)
const props=defineProps({config:Object,rules:Array,split:Boolean})
const tab=inject('settingsTab')
function choose(e){
  const code=e.target.value
  props.config.serialRule=code||null
  if(!props.split)return
  const pattern=props.config.pattern||'{序号}_{分组}'
  if(code&&!pattern.includes('{流水号}'))props.config.pattern='{流水号}_'+pattern
  if(!code)props.config.pattern=pattern.replace(/^\{流水号\}_/,'').replaceAll('{流水号}','')
}
</script>
<template>
<div class="serial-picker">
  <label>流水号规则
    <select aria-label="流水号规则" :value="config.serialRule||''" @change="choose">
      <option value="">不使用流水号</option>
      <option v-for="r in rules" :key="r.id" :value="r.code">{{r.name}} · {{r.nextPreview||'号段已用完'}}</option>
    </select>
  </label>
  <a v-if="isAdmin" href="#settings" @click="tab='serials'">管理规则</a>
  <small v-if="config.serialRule">试算不占号，导出时按文件取号。</small>
</div>
</template>
<style scoped>
.serial-picker{display:flex;align-items:center;flex-wrap:wrap;gap:6px 12px;min-width:0;margin-top:6px}
label{max-width:100%}
.serial-picker select{max-width:100%;height:32px}
a{color:var(--green)}
</style>
