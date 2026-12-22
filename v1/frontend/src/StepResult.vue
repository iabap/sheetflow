<script setup>
import {computed,ref,watch,nextTick} from 'vue'
import {description} from './flow.js'
import {upstreamRows} from './stepComparison.js'
import {destinations,fileForRow,sourceIndex} from './flowTrace.js'
import StepComparison from './StepComparison.vue'

const props=defineProps({section:String,item:Object,plan:Object,layout:Boolean,result:Object,selected:Object,
  prior:Object,traces:Map,focus:Object,trace:Object})
const emit=defineEmits(['follow','preview','locate'])
const table=ref(null),changesOnly=ref(false)
const isStep=computed(()=>props.section==='steps')
const isOutput=computed(()=>props.section==='outputs')
const isFile=computed(()=>isOutput.value&&!props.layout&&props.result.files)
const before=computed(()=>props.result.stages.find(s=>s.name===props.item.input))
const summary=computed(()=>{
  const s=props.item
  if(s.op==='group')return s.keys.length?'按'+s.keys.map(k=>'「'+k+'」').join('、')+'分组':'对整张表汇总'
  if(s.op==='calc'){
    const symbol={add:'+',sub:'−',mul:'×',div:'÷'}[s.fn]
    if(symbol)return s.as+' = '+s.field+' '+symbol+' '+s.arg
  }
  return description(s)
})
const added=computed(()=>new Set(isStep.value&&before.value?
  props.selected.fields.filter(f=>!before.value.fields.includes(f)):[]))
const row=ref(-1),field=ref('')
const record=computed(()=>props.selected.rows[row.value])
const matchingTrace=computed(()=>!isOutput.value&&props.trace?.input===props.selected.name?props.trace:null)
const relevant=computed(()=>matchingTrace.value?.rows)
const subset=ref(false)
const visibleRows=computed(()=>props.selected.rows.map((r,i)=>({r,i})).filter(({r,i})=>
  (!subset.value||!relevant.value||relevant.value.includes(i))&&
  (!changesOnly.value||!props.prior||r.values.some((v,j)=>props.prior.rows[i]?.values[j]!==v))))
const sourceRows=computed(()=>record.value?.origins.map(o=>({...o,
  index:sourceIndex(props.result.stages.find(s=>s.name===o.source),o)})))
// The comparison already explains filter/group/dedup counts.
const notes=computed(()=>props.selected.notes.filter(note=>!isStep.value||
  !/^(筛除 \d+ 行|\d+ 行 → \d+ 组|去除 \d+ 行重复记录)$/.test(note)))
const next=computed(()=>isOutput.value?[]:props.plan.steps.filter(s=>s.input===props.item.name||s.right===props.item.name))
const possible=computed(()=>props.result.workbook?.traces?.filter(t=>t.input===props.item.name&&
  (!field.value||field.value===t.field))||[])
const links=computed(()=>isOutput.value||!record.value?[]:destinations(props.traces,props.item.name,row.value,field.value))
const other=computed(()=>possible.value.length&&record.value&&props.result.files?
  fileForRow(props.result,props.plan.split,props.selected,row.value):-1)
const bindings=computed(()=>props.layout&&!isOutput.value?(props.plan.bindings||[]).filter(b=>b.input===props.item.name):[])
function pick(i,f){
  row.value=i
  field.value=f||''
}
watch([()=>props.selected,()=>props.focus],async()=>{
  changesOnly.value=false
  subset.value=!!relevant.value&&['count','sum'].includes(matchingTrace.value.mode)
  const op=props.item.op
  let first=-1
  if(isStep.value&&props.selected.rows.length){
    if(['calc','formula','if','ledger'].includes(op))first=0
    if(op==='group'){
      const merged=props.selected.rows.findIndex((_,i)=>upstreamRows(props.item,props.result.stages,i).length>1)
      first=Math.max(0,merged)
    }
  }
  pick(props.focus?.row??first,props.focus?.field??(first>=0?props.item.as:''))
  await nextTick()
  const el=table.value
  if(!el)return
  const cell=el.querySelector('.target')||el.querySelector('th.marked')
  el.scrollLeft=cell?Math.max(0,cell.offsetLeft+cell.offsetWidth-el.clientWidth+16):0
  el.scrollTop=cell?Math.max(0,cell.offsetTop-90):0
},{immediate:true,flush:'post'})
watch(visibleRows,list=>{if(row.value>=0&&!list.some(entry=>entry.i===row.value))pick(-1)})
</script>
<template>
  <section class="result">
    <div class="edit-top">
      <h2>试算结果</h2>
      <small>{{isFile?'当前文件 · '+result.files[result.index].name:result.files?'全部分组':'全部数据'}} · {{selected.count}} 行 · {{selected.fields.length}} 列</small>
    </div>
    <p class="description">{{summary}}</p>
    <StepComparison v-if="isStep" :step="item" :stages="result.stages" :row="row" :field="field" @follow="(...args)=>emit('follow',...args)"/>
    <p v-for="note in notes" :key="note">{{note}}</p>
    <p v-if="prior" class="version">上次 {{prior.count}} 行 → 本次 {{selected.count}} 行，按相同位置对比。
      <label><input type="checkbox" v-model="changesOnly">只看变化行</label></p>
    <div class="scope" v-if="matchingTrace">
      <template v-if="['sum','count'].includes(matchingTrace.mode)">
        <label><input v-model="subset" type="checkbox"> 仅看本格参与行</label>
        <span>「{{matchingTrace.field}}」共 {{matchingTrace.total}} 行，样本中可查看 {{relevant.filter(i=>selected.rows[i]).length}} 行</span>
      </template>
      <span v-else-if="!matchingTrace.total">当前文件没有对应记录。</span>
      <span v-else-if="!selected.rows[relevant[0]]">取自第 {{relevant[0]+1}} 行，超出前 30 行样本。下表为步骤预览。</span>
      <span v-else>成品取自「{{matchingTrace.field}}」第 {{relevant[0]+1}} 行</span>
    </div>
    <div class="data-scroll" ref="table">
      <table aria-label="步骤试算结果">
        <thead><tr><th>源表行</th><th v-for="f in selected.fields" :key="f" :class="{added:added.has(f),marked:field===f}">
          {{f}}<small v-if="added.has(f)"> 新增</small>
        </th></tr></thead>
        <tbody>
          <tr v-for="{r,i} in visibleRows" :key="i" :class="{active:row===i}">
            <td><button class="link" :aria-label="'查看第 '+(i+1)+' 行来源'" :title="r.originCount===1&&r.origins?.length?r.origins[0].sheet+' · 第 '+r.origins[0].row+' 行':'点击查看来源'" @click="pick(i)">{{r.originCount===1&&r.origins?.length?'第 '+r.origins[0].row+' 行':'共 '+r.originCount+' 行'}}</button></td>
            <td v-for="(v,j) in r.values" :key="j" :class="{added:added.has(selected.fields[j]),target:row===i&&field===selected.fields[j],
                changed:prior&&prior.rows[i]?.values[j]!==v}" @click="pick(i,selected.fields[j])"
                :title="prior?'上次 '+(prior.rows[i]?.values[j]??'无'):v">{{v||'—'}}</td>
          </tr>
        </tbody>
      </table>
      <p v-if="!visibleRows.length" class="no-rows">{{selected.count?'样本中无符合条件的记录':'此步没有结果行'}}</p>
    </div>
    <p>{{selected.count>30?'仅预览前 30 行。':''}}点击数据查看来源{{isOutput?'':'与去向'}}。{{changesOnly&&prior?'当前显示 '+visibleRows.length+' 行变化。':''}}</p>
    <div class="routes" v-if="links.length||other>=0&&other!==result.index">
      <span>成品位置</span>
      <button v-for="t in links" :key="t.sheet+'!'+t.address" class="link" @click="emit('preview',t)">{{t.sheet}} {{t.address}} →</button>
      <button v-if="!links.length&&other>=0&&other!==result.index" class="link"
        @click="emit('preview',{index:other,input:item.name,row,field})">查看对应文件 · {{result.files[other].name}} →</button>
    </div>
    <div v-if="record" class="origin">
      <b>第 {{row+1}} 行来自 {{record.originCount}} 条记录</b>
      <p v-for="(o,i) in sourceRows" :key="i"><strong>{{o.source}}</strong><span>{{o.file}} · {{o.sheet}}</span>
        <button v-if="o.index>=0&&section!=='sources'" class="link" @click="emit('follow',o.source,o.index,field)">第 {{o.row}} 行 →</button>
        <span v-else>第 {{o.row}} 行</span>
      </p>
      <small v-if="record.originCount>30">这里只展示前 30 条来源。</small>
    </div>
    <div class="routes" v-if="isOutput||next.length">
      <span>{{isOutput?'取值来源':'后续加工'}}</span>
      <button v-if="isOutput" class="link" @click="emit('follow',item.input,-1)">{{item.input}}</button>
      <button v-for="s in next" :key="s.name" class="link" @click="emit('follow',s.name,-1)">{{s.name}} →</button>
    </div>
    <details v-if="bindings.length" class="used">
      <summary>模板取值 · {{bindings.length}} 处标注</summary>
      <button v-for="b in bindings" :key="b.sheet+'!'+b.cell" class="link"
        @click="emit('locate',{type:'binding',name:b.sheet,cell:b.cell})">{{b.field}} → {{b.sheet}} {{b.cell}}</button>
    </details>
  </section>
</template>
<style scoped>
.result .edit-top{margin:0 0 6px}
.edit-top small,.routes button{overflow-wrap:anywhere;white-space:normal;min-width:0}
.data-scroll{position:relative}
.data-scroll td.added,.data-scroll th.added,.data-scroll th.marked{color:#0a6543;background:#e6f5ec;font-weight:600}
.data-scroll th.added small{color:var(--green);font-size:10px}
.data-scroll td.changed{background:#fff4cc}
.data-scroll td.target{color:var(--green);box-shadow:inset 0 0 0 2px var(--green);font-weight:600}
.data-scroll .no-rows{text-align:center;padding:15px}
.scope,.routes,.version{display:flex;align-items:center;gap:4px 10px;flex-wrap:wrap;margin-top:9px;font-size:12px;color:var(--secondary)}
.scope{color:var(--green)}
.routes button{max-width:100%;text-align:left;font-weight:550}
.result .origin{max-height:235px;overflow:auto;box-shadow:none;padding:10px 12px}
.result .origin p{align-items:center;padding:4px 0}
.used{font-size:12px;margin-top:12px;color:var(--secondary)}
.used button{white-space:normal;overflow-wrap:anywhere}
</style>
