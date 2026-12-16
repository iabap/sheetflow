<script setup>
import {computed} from 'vue'
const props=defineProps({current:String,plan:Object,result:Object,layout:Boolean,filesReady:Boolean,awaiting:Boolean,home:Boolean})
defineEmits(['go'])
const stages=computed(()=>{
  const {plan,result,layout,filesReady}=props
  const ran=!!result&&!result.error
  const count=plan.steps.length
  const output=layout?plan.bindings?.length:plan.outputs.length
  return [
    {id:'sources',title:'导入资料',done:filesReady,info:filesReady?plan.sources.length+' 个数据源':'待导入'},
    {id:'steps',title:'加工数据',done:ran&&!!count,info:props.awaiting?'待确认':count?count+' 步'+(ran?'':' · 待试算'):'按需添加'},
    {id:'outputs',title:layout||props.home?'标注模板':'配置输出',done:ran&&!!output,info:layout?(output||0)+' 处标注':output+' 张表'},
    {id:'final',title:'最终预览',done:!!result?.workbook&&!props.awaiting,info:props.awaiting?'待应用':result?.workbook?(result.files?.length||1)+' 份文件':'待预览'}
  ]
})
</script>
<template>
  <nav aria-label="模板设计阶段" class="stages" :class="{intro:home}">
    <template v-for="(s,i) in stages" :key="s.id">
      <svg v-if="i" viewBox="0 0 16 16" aria-hidden="true"><path d="m6 4 4 4-4 4"/></svg>
      <component :is="home?'div':'button'" :aria-label="s.title" :aria-current="current===s.id?'step':null"
        :class="{done:s.done}" :disabled="!home&&s.id==='final'&&awaiting" @click="!home&&$emit('go',s.id)">
        <span aria-hidden="true">
          <svg v-if="s.done&&current!==s.id" viewBox="0 0 16 16"><path d="m3 8 3 3 7-7"/></svg>
          <template v-else>{{i+1}}</template>
        </span>
        {{s.title}}<small v-if="!home">{{s.info}}</small>
      </component>
    </template>
  </nav>
</template>
<style scoped>
.stages{display:grid;grid-template-columns:1fr auto 1fr auto 1fr auto 1fr;border-top:var(--edge);padding:0 16px;gap:5px}
.stages :is(button,div){display:flex;align-items:center;justify-content:center;gap:8px;position:relative;height:48px;padding:0 3px;border:0;border-radius:0;min-width:0;font-size:13px;font-weight:550;color:var(--secondary);background:none;white-space:nowrap}
.stages svg{width:15px;height:15px;fill:none;stroke:#a2b1a9;stroke-width:1.5;stroke-linecap:round;stroke-linejoin:round}
.stages span{display:grid;place-items:center;width:21px;height:21px;border:1px solid #c7d4ce;border-radius:50%;font-size:11px}
.stages .done span{color:var(--green);background:var(--soft);border-color:transparent}
.stages span svg{stroke:currentColor;stroke-width:2}
.stages :is(button,div)[aria-current=step]{color:var(--green);font-weight:650}
.stages [aria-current=step] span{background:var(--green);color:white;border-color:transparent}
.stages [aria-current=step]:after{content:"";position:absolute;inset:auto 4% -1px;height:3px;border-radius:3px;background:var(--green)}
.stages button:not(:disabled):hover{color:var(--green);background:#f6faf8}
.stages small{font-weight:400}
.intro{border-bottom:var(--edge)}
@media(max-width:850px){.stages small{display:none}.stages{padding:0 6px;gap:0}}
@media(max-width:540px){.stages :is(button,div){gap:4px;font-size:12px;height:42px}.stages span{width:17px;height:17px}.stages>svg{width:9px}}
@media(max-width:365px){.stages span{display:none}}
</style>
