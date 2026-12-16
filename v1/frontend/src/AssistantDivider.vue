<script setup>
import {computed,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import {assistantSize,defaultAssistantWidth} from './assistantPane.js'

const emit=defineEmits(['resize'])
const handle=ref(null),total=ref(0),drag=ref(null)
const storageKey='sheetflow.assistantWidth'
const preferred=ref({width:defaultAssistantWidth,split:false})
const size=computed(()=>assistantSize(total.value,preferred.value))
const hint=computed(()=>'拖动或按左右方向键调整宽度，双击或按回车'+(preferred.value.split?'恢复原宽度':'平分工作区'))
let observer
onMounted(()=>{
  try{
    const saved=JSON.parse(sessionStorage.getItem(storageKey))
    if(Number.isFinite(saved?.width))preferred.value={width:saved.width,split:saved.split===true}
  }catch{ /* Storage is optional. */ }
  const workspace=handle.value.parentElement
  total.value=workspace.clientWidth
  observer=new ResizeObserver(([entry])=>{total.value=entry.contentRect.width})
  observer.observe(workspace)
})
onBeforeUnmount(()=>observer?.disconnect())
watch(size,({width})=>emit('resize',width))
function remember(){
  try{sessionStorage.setItem(storageKey,JSON.stringify(preferred.value))}catch{ /* Private browsing. */ }
}
function toggle(){
  if(drag.value)return
  if(Math.abs(preferred.value.width-total.value/2)<1)preferred.value={width:defaultAssistantWidth,split:false}
  else preferred.value.split=!preferred.value.split
  remember()
}
function adjust(width){
  preferred.value={width:assistantSize(total.value,{width}).width,split:false}
}
function keydown(event){
  const {min,max,width}=size.value
  const widths={ArrowLeft:width+24,ArrowRight:width-24,Home:min,End:max}
  if(!Object.hasOwn(widths,event.key)||drag.value)return
  event.preventDefault()
  adjust(widths[event.key])
  remember()
}
function start(event){
  if(event.button!==0||!event.isPrimary||drag.value)return
  event.currentTarget.setPointerCapture(event.pointerId)
  drag.value={id:event.pointerId,x:event.clientX,width:size.value.width}
}
function move(event){
  const start=drag.value
  if(!start||start.id!==event.pointerId)return
  const change=start.x-event.clientX
  if(Math.abs(change)<2&&!start.moved)return
  start.moved=true
  adjust(start.width+change)
}
function end(event){
  if(drag.value?.id!==event.pointerId)return
  if(drag.value.moved)remember()
  drag.value=null
}
</script>
<template>
  <div ref="handle" role="separator" tabindex="0" aria-label="模板助手宽度" aria-orientation="vertical"
    class="assistant-divider" :class="{dragging:drag}" :title="hint" :aria-description="hint"
    :aria-valuemin="size.min" :aria-valuemax="size.max" :aria-valuenow="size.width"
    :aria-valuetext="preferred.split?'平分工作区':Math.round(size.width)+' 像素'"
    @pointerdown="start" @pointermove="move" @pointerup="end" @pointercancel="end" @lostpointercapture="end"
    @dblclick="toggle" @keydown.enter.prevent="!$event.repeat&&toggle()" @keydown="keydown">
    <span aria-hidden="true"></span>
  </div>
</template>
<style scoped>
.assistant-divider{
  position:absolute;inset-block:0;right:calc(var(--assistant-width) - 7px);width:14px;z-index:2;
  cursor:col-resize;user-select:none;touch-action:none
}
.assistant-divider::before{content:'';position:absolute;inset:0 6px}
.assistant-divider span{
  position:sticky;top:46vh;display:block;margin-inline:auto;width:6px;height:42px;
  border-radius:6px;background:#a6bfb3;box-shadow:0 0 0 2px white
}
.assistant-divider:is(:hover,:focus-visible,.dragging)::before{background:var(--accent-border)}
.assistant-divider:is(:hover,:focus-visible,.dragging) span{background:var(--green)}
@media(max-width:1050px){.assistant-divider{display:none}}
</style>
