<script setup>
import {computed,ref,watch,nextTick} from 'vue'
import WorkbookPreview from './WorkbookPreview.vue'
import {modes} from './flow.js'
const props=defineProps({result:Object,traces:Map,target:Object,layout:Boolean})
const emit=defineEmits(['follow','locate','focus'])
const cell=ref(props.target),chosen=ref(-1),tools=ref(null)
const trace=computed(()=>props.traces.get(cell.value?.sheet)?.get(cell.value?.cell))
const stage=computed(()=>props.result.stages.find(s=>s.name===trace.value?.input))
const value=computed(()=>{
  if(!cell.value)return ''
  const {sheet,cell:at,text}=cell.value
  if(text!=null)return text
  const page=props.result.workbook.sheets.find(s=>s.name===sheet)
  return page?.lines.flatMap(l=>l.cells).find(c=>c.address===at)?.text
})
const sample=computed(()=>trace.value?.rows.filter(i=>stage.value?.rows[i])||[])
const aggregate=computed(()=>['sum','count'].includes(trace.value?.mode))
watch(trace,()=>{chosen.value=aggregate.value?-1:(sample.value[0]??-1)},{immediate:true})
watch(()=>props.result,()=>pick(null))
function pick(target){
  cell.value=target
  emit('focus',target)
  if(target)nextTick(()=>tools.value?.scrollIntoView({block:'nearest'}))
}
function inspect(){
  const t=trace.value
  emit('follow',t.input,chosen.value,t.field,{target:cell.value,trace:t})
}
</script>
<template>
  <WorkbookPreview :result="result.workbook" :traces="traces" :active-cell="cell" @pick="pick" @sheet="pick(null)">
    <template #trace>
      <div class="trace-tools" ref="tools" v-if="trace">
        <div class="route">
          <b>{{cell.sheet}} {{cell.cell}}　{{value||'空值'}}</b>
          <span>取自 {{trace.input}} · {{trace.field}}</span>
          <span>{{modes[trace.mode]}}<template v-if="aggregate"> · {{trace.total}} 行</template></span>
          <button v-if="layout" class="link" @click="emit('locate',{type:'binding',name:trace.sheet,cell:trace.cell})">原标注 {{trace.cell}}</button>
        </div>
        <div class="route">
          <select v-if="aggregate&&sample.length" v-model="chosen" aria-label="选择追溯记录">
            <option :value="-1">查看参与行</option>
            <option v-for="i in sample" :key="i" :value="i">第 {{i+1}} 行 · {{stage.rows[i].values[stage.fields.indexOf(trace.field)]||'空值'}}</option>
          </select>
          <span v-if="!trace.total">当前文件无对应记录</span>
          <span v-else-if="!aggregate&&trace.rows.length">取值表第 {{trace.rows[0]+1}} 行</span>
          <span v-if="trace.total>sample.length">前 30 行样本中有 {{sample.length}} 行可查看</span>
          <button class="primary" @click="inspect">查看取值来源 →</button>
          <button class="link" @click="pick(null)">取消选中</button>
        </div>
      </div>
      <div v-else class="trace-tools"><span class="signal"></span>点击浅绿色单元格，查看取值规则和原始记录。</div>
    </template>
  </WorkbookPreview>
</template>
<style scoped>
.trace-tools,.route{display:flex;gap:6px 12px;align-items:center;flex-wrap:wrap}
.trace-tools{scroll-margin-top:90px;padding:8px 14px;font-size:12px;line-height:1.6;color:var(--secondary);overflow-wrap:anywhere;border-bottom:var(--edge)}
.trace-tools b{color:var(--green);font-size:13px}
.route+.route{margin-left:auto}
.signal{width:12px;height:12px;background:#e1f4ea;border:1px solid #85bfa0;border-radius:2px}
.trace-tools button.primary,.trace-tools select{height:29px;max-width:100%;min-width:0;font-size:12px}
</style>
