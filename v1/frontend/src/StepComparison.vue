<script setup>
import {computed,ref,watch} from 'vue'
import {functions} from './flow.js'
import {amount,calculation,changeSummary,excludedRows,upstreamRows,valueAt} from './stepComparison.js'

const props=defineProps({step:Object,stages:Array,row:{type:Number,default:-1},field:String})
const emit=defineEmits(['follow'])
const stage=name=>props.stages.find(s=>s.name===name)
const output=computed(()=>stage(props.step.name))
const input=computed(()=>stage(props.step.input))
const right=computed(()=>['join','append','reconcile'].includes(props.step.op)&&stage(props.step.right))
const selected=computed(()=>output.value?.rows[props.row])
const matches=computed(()=>upstreamRows(props.step,props.stages,props.row))
const rightMatches=computed(()=>right.value?upstreamRows(props.step,props.stages,props.row,right.value.name):[])
const metrics=computed(()=>props.step.metrics||[])
const metricsTable=ref(null)
watch([metricsTable,()=>props.field],()=>{
  const viewport=metricsTable.value
  if(!viewport)return
  const cell=viewport.querySelector('th.focus')
  viewport.scrollLeft=cell?Math.max(0,cell.offsetLeft+cell.offsetWidth-viewport.clientWidth+12):0
},{flush:'post'})
const partialGroup=computed(()=>input.value.count>input.value.rows.length&&
  matches.value.reduce((sum,i)=>sum+input.value.rows[i].originCount,0)!==selected.value?.originCount)
const math=computed(()=>selected.value&&matches.value.length&&['calc','if','formula','ledger'].includes(props.step.op)
  ?calculation(props.step,input.value,output.value,props.row):null)
const expanded=ref(false)
watch([()=>props.stages,()=>props.step],()=>{expanded.value=false})
const excluded=computed(()=>excludedRows(input.value,output.value))
const filterFields=computed(()=>{
  const {field,constant,arg}=props.step
  return [...new Set([field,!constant&&arg,...input.value.fields])].filter(f=>input.value.fields.includes(f)).slice(0,4)
})
function follow(table){
  const indexes=upstreamRows(props.step,props.stages,props.row,table.name)
  const metric=metrics.value.find(m=>m.as===props.field)
  const field=[metric?.field,props.field,props.step.field].find(f=>table.fields.includes(f))
  const partial=props.step.op==='group'&&partialGroup.value
  emit('follow',table.name,indexes.length===1&&!partial?indexes[0]:-1,field)
}
function metricValue(metric,i,result=false){
  if(!result&&metric.fn==='count')return '1'
  const value=valueAt(result?output.value:input.value,i,result?metric.as:metric.field)
  return metric.fn==='first'?value:amount(value)
}
</script>

<template>
  <div v-if="input&&output" class="comparison" aria-label="本次加工前后对比">
    <div class="path">
      <span>{{right?(step.op==='reconcile'?'流水':'左表'):'输入'}}</span>
      <button class="link" @click="follow(input)">{{input.name}} · {{input.count}} 行</button>
      <template v-if="right">
        <span>＋ {{step.op==='reconcile'?'底稿':'右表'}}</span>
        <button class="link" @click="follow(right)">{{right.name}} · {{right.count}} 行</button>
      </template>
      <b>→ {{output.count}} 行</b>
      <button v-if="step.op==='filter'&&input.count>output.count" class="link disclosure"
        :aria-expanded="expanded" @click="expanded=!expanded">{{expanded?'收起':'查看'}}筛除的 {{input.count-output.count}} 行</button>
      <span v-else class="effect">{{changeSummary(step,input,output)}}</span>
    </div>

    <template v-if="expanded&&step.op==='filter'">
      <small v-if="excluded.length<input.count-output.count">仅展示预览中可以确认的 {{excluded.length}} 行，共筛除 {{input.count-output.count}} 行。</small>
      <div v-if="excluded.length" class="scroll">
        <table aria-label="被筛除的输入行">
          <thead><tr><th>输入位置</th><th v-for="f in filterFields" :key="f">{{f}}</th></tr></thead>
          <tbody><tr v-for="i in excluded" :key="i">
            <td><button class="link" @click="emit('follow',step.input,i,step.field)">第 {{i+1}} 行</button></td>
            <td v-for="f in filterFields" :key="f" :class="{focus:f===step.field}">{{valueAt(input,i,f)||'空'}}</td>
          </tr></tbody>
        </table>
      </div>
    </template>
    <div v-if="math" class="math" :aria-label="'第 '+(row+1)+' 行计算过程'">
      <small>第 {{row+1}} 行{{step.op==='if'?' · 判断条件':''}}</small>
      <template v-for="(t,i) in math.terms" :key="i">
        <span v-if="i">{{t.operator||math.operator||'、'}}</span>
        <button v-if="t.field" class="operand" :title="'查看「'+input.name+'」中的'+t.field"
          :aria-label="'查看上游 '+input.name+' 第 '+(matches[0]+1)+' 行 · '+t.label+' '+(t.value||'空')"
          @click="emit('follow',step.input,matches[0],t.field)">
          <small>{{t.label}}</small><b>{{t.value||'空'}}</b>
        </button>
        <div v-else class="operand"><small>{{t.label}}</small><b>{{t.value||'空'}}</b></div>
      </template>
      <span v-if="step.op==='if'&&math.terms.length===1">{{math.operator}}</span>
      <span>{{math.equals}}</span>
      <div class="operand answer"><small>{{math.label}}</small><b>{{math.value||'空'}}</b></div>
    </div>
    <template v-else-if="selected&&step.op==='group'">
      <div class="legend">
        <b>第 {{row+1}} 组</b>
        <span v-if="partialGroup">仅显示匹配到的 {{matches.length}} 行样本，汇总值按全组计算。</span>
        <span v-else-if="matches.length===1">本组仅有 1 行</span>
        <span v-else>{{matches.length}} 行合为 1 行</span>
      </div>
      <div v-if="matches.length" ref="metricsTable" class="scroll">
        <table aria-label="本组汇总前后">
          <thead><tr><th>输入位置</th><th v-for="m in metrics" :key="m.as" :class="{focus:field===m.as}">
            {{m.fn==='count'?'行数':m.field}} · {{functions[m.fn]}}
          </th></tr></thead>
          <tbody><tr v-for="i in matches" :key="i">
            <td><button class="link" @click="emit('follow',step.input,i,metrics.find(m=>m.as===field)?.field)">第 {{i+1}} 行</button></td>
            <td v-for="m in metrics" :key="m.as" :class="{focus:field===m.as}">{{metricValue(m,i)||'空'}}</td>
          </tr></tbody>
          <tfoot><tr><th>汇总结果</th><td v-for="m in metrics" :key="m.as" :title="m.as">{{metricValue(m,row,true)||'空'}}</td></tr></tfoot>
        </table>
      </div>
    </template>
    <div v-else-if="selected&&(matches.length===1||rightMatches.length===1)" class="legend">
      <button v-if="matches.length===1" class="link" @click="follow(input)">{{right?'左表':'输入'}}第 {{matches[0]+1}} 行</button>
      <span v-if="matches.length===1&&rightMatches.length===1">＋</span>
      <button v-if="rightMatches.length===1" class="link" @click="follow(right)">右表第 {{rightMatches[0]+1}} 行</button>
      → 结果第 {{row+1}} 行
    </div>
  </div>
</template>

<style scoped>
.comparison{font-size:12px;color:var(--secondary);margin:8px 0;overflow-wrap:anywhere}
.path,.math,.legend{display:flex;align-items:center;flex-wrap:wrap;gap:4px 8px}
.path{padding:6px 10px;background:#f4f8f6;border-radius:6px}
.path b,.legend b{color:var(--ink)}
.comparison button.link{font-weight:550;padding:3px 2px;height:auto;white-space:normal;overflow-wrap:anywhere;max-width:100%;text-align:left}
.effect,.disclosure{margin-left:auto}
.disclosure:after{content:'';display:inline-block;width:6px;height:6px;border-right:1.5px solid;border-bottom:1.5px solid;transform:translateY(-2px) rotate(45deg);margin:0 4px 0 9px}
.disclosure[aria-expanded=true]:after{transform:translateY(1px) rotate(225deg)}
.legend,.comparison>small{display:flex;margin-top:8px}
.math{gap:3px 10px;margin-top:6px}
.math>span{font-size:15px;color:var(--muted)}
.math .operand{height:auto;border:none;padding:5px 10px;display:grid;gap:1px;text-align:center;max-width:100%;min-width:0}
.operand b{display:block;font-size:16px;color:var(--ink);font-weight:600}
.math button.operand small{text-decoration:underline dotted var(--muted);text-underline-offset:3px}
.math button.operand:hover{background:var(--soft)}
.operand.answer b,.operand.answer small,.focus{color:var(--green)}
.scroll{position:relative;overflow:auto;max-height:206px;margin-top:6px;scrollbar-width:thin}
table{border-spacing:0;white-space:nowrap;text-align:right;width:100%;font-size:12px}
th,td{border-bottom:var(--edge);padding:5px 9px;max-width:300px;overflow:hidden;text-overflow:ellipsis}
th{font-weight:550}
th:first-child,td:first-child{text-align:left}
thead th{position:sticky;top:0;background:var(--bg-subtle)}
tfoot :is(th,td){position:sticky;bottom:0;background:#e8f5ed;color:var(--green);font-weight:600}
.focus{background:#f0f9f4}
.comparison tbody tr{cursor:default}
@media(max-width:720px){.math{gap:2px}.math .operand{padding:3px 5px}.operand b{font-size:14px}}
</style>
