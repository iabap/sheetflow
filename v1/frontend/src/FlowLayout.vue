<script setup>
import {computed,ref,watch} from 'vue'
import WorkbookPreview from './WorkbookPreview.vue'
import TracePreview from './TracePreview.vue'
import {modes,bindingProblem,detailBands} from './flow.js'
const props=defineProps({layout:Object,bindings:Array,fields:Object,result:Object,ready:Boolean,traces:Map,trialResult:Object})
const emit=defineEmits(['annotate','trial','bind','remove','detach','upload','follow'])
const selected=ref(null),input=ref(''),field=ref(''),mode=ref('rows')
const filled=ref(false),endRow=ref(''),subtotalRow=ref(''),replaceFormula=ref(false)
const book=computed(()=>props.layout.book)
const bands=computed(()=>detailBands(props.bindings).map(rows=>({
  sheet:rows[0].sheet,row:Number(rows[0].cell.match(/\d+$/)[0]),input:rows[0].input,fields:rows.map(b=>b.field)
})))
const band=computed(()=>bands.value.find(b=>b.sheet===selected.value?.sheet&&b.row===Number(selected.value.cell.match(/\d+$/)[0])))
const unmarked=computed(()=>book.value.sheets.map(s=>s.name).filter(name=>!props.bindings.some(b=>b.sheet===name)))
const target=computed(()=>selected.value&&book.value.sheets.find(s=>s.name===selected.value.sheet)?.lines.flatMap(l=>l.cells).find(c=>c.address===selected.value.cell))
const current=computed(()=>props.bindings.find(b=>b.sheet===selected.value?.sheet&&b.cell===selected.value?.cell))
const warning=computed(()=>selected.value?bindingProblem(book.value,{...selected.value,mode:mode.value,replaceFormula:replaceFormula.value}):'')
function pick(at){
  selected.value=at
  const old=current.value
  endRow.value=old?.endRow??''
  subtotalRow.value=old?.subtotalRow??''
  replaceFormula.value=old?.replaceFormula===true
  input.value=old?.input||band.value?.input||input.value||Object.keys(props.fields).at(-1)||''
  field.value=old?.field||''
  mode.value=old?.mode||(target.value?.across>1||target.value?.down>1?'first':'rows')
}
defineExpose({showBindings(){filled.value=false},locate(at){filled.value=false;pick(at)}})
function changeMode(value){
  if((value==='serial')!==(mode.value==='serial'))field.value=''
  mode.value=value
}
function mark(){
  if((mode.value!=='serial'&&!field.value)||!selected.value||warning.value)return
  emit('bind',{...selected.value,input:mode.value==='serial'?'':input.value,field:field.value,mode:mode.value,
    ...(mode.value==='rows'&&endRow.value?{endRow:endRow.value,...(subtotalRow.value?{subtotalRow:subtotalRow.value}:{})}:{}),
    ...(replaceFormula.value?{replaceFormula:true}:{})})
}
watch(()=>props.result,v=>{filled.value=!!v},{immediate:true})
</script>
<template>
<div class="layout-editor">
  <div class="edit-top">
    <h2>Excel 版式 · {{layout.file.name}}</h2>
    <div class="actions">
      <button class="link" @click="emit('upload')">更换模板</button>
      <button class="link" @click="emit('detach')">移除版式</button>
    </div>
  </div>
  <p>保留固定文字、样式和合并区域。导出保留内嵌 PNG、JPEG、普通批注和页面打印设置。有预留行时，在首行的一处标注填写替换结束行，整个区间会按整行重建。</p>
  <p v-if="layout.removed.length" class="alert">已移除 {{layout.removed.length}} 个不支持的公式，涉及 {{layout.removed.slice(0,8).join('、')}}。请核对后再使用。</p>
  <p v-if="bindings.length&&unmarked.length" class="alert">以下工作表还没有标注，将保留模板内容和公式。请核对「{{unmarked.join('」「')}}」。</p>
  <div class="actions controls">
    <button class="primary" :disabled="!ready" @click="emit('annotate')">AI 标注与配置</button>
    <div class="views">
      <button :aria-pressed="!filled" @click="filled=false">单元格标注</button>
      <button :aria-pressed="filled" :disabled="!bindings.length" @click="result?filled=true:emit('trial')">填充预览</button>
    </div>
    <small class="count-pill">{{bindings.length}} 处标注</small>
  </div>
  <p v-if="!ready">先在左侧添加数据文件并运行试算，助手才能将表头和模板关联。</p>
  <p v-else>每段明细选一行作为样板，标为「逐行展开」。同一行使用同一取值表，不同行可以取自不同表。助手会读取短标签、位置和字段名。</p>
  <details v-if="bands.length" open>
    <summary>动态明细 · {{bands.length}} 段</summary>
    <p v-for="b in bands" :key="b.sheet+b.row">{{b.sheet}} · 原第 {{b.row}} 行 ← {{b.input}}（{{b.fields.join('、')}}）</p>
  </details>
  <div v-if="selected&&!filled" class="binding">
    <b>{{selected.sheet}} · {{selected.cell}}</b>
    <label v-if="target?.text.startsWith('=')"><input type="checkbox" v-model="replaceFormula">覆盖此格公式</label>
    <template v-if="!target?.text.startsWith('=')||replaceFormula">
      <label v-if="mode==='serial'">前缀<input v-model="field" aria-label="前缀" placeholder="例如 发函编号："></label>
      <template v-else>
      <label>取值表<select aria-label="标注取值表" v-model="input" @change="field=''"><option v-for="(_,name) in fields" :key="name">{{name}}</option></select></label>
      <label>字段<select aria-label="标注字段" v-model="field"><option value="">选择字段</option><option v-for="f in fields[input]" :key="f">{{f}}</option></select></label>
      </template>
      <label>填入方式<select aria-label="填入方式"  :value="mode" @change="changeMode($event.target.value)"><option v-for="(v,k) in modes" :value="k" :key="k">{{v}}</option></select></label>
      <label v-if="mode==='rows'">整行替换至（选填）<input type="number" min="1" v-model.number="endRow" placeholder="原结束行号"></label>
      <label v-if="mode==='rows'&&endRow">小计样式行<input type="number" min="1" :max="endRow" v-model.number="subtotalRow" placeholder="选填"></label>
      <button :disabled="(mode!=='serial'&&!field)||!!warning" @click="mark">确认标注</button>
      <small v-if="target?.text">将替换原内容「{{target.text}}」</small>
    </template>
    <small v-if="warning">{{warning}}</small>
    <button v-if="current" class="link" @click="emit('remove',current)">取消此标注</button>
  </div>
  <TracePreview v-if="filled&&result" :result="trialResult" :traces="traces" layout
    @follow="(...args)=>emit('follow',...args)" @locate="rule=>{filled=false;pick({sheet:rule.name,cell:rule.cell})}"/>
  <WorkbookPreview v-else :result="book" bindable :bindings="bindings" :active-cell="selected" @pick="pick"/>
  <details v-if="bindings.length">
    <summary>核对全部标注（{{bindings.length}}）</summary>
    <div class="mapped" v-for="b in bindings" :key="b.sheet+'!'+b.cell">
      <span>{{b.sheet}} · {{b.cell}} ← {{b.input}} · {{b.field}}（{{modes[b.mode]}}）{{b.endRow?'整行替换至第 '+b.endRow+' 行':''}}{{b.subtotalRow?' · 小计样式第 '+b.subtotalRow+' 行':''}}{{b.replaceFormula?' · 覆盖公式':''}}</span>
      <button class="link" @click="emit('remove',b)">移除</button>
    </div>
  </details>
</div>
</template>
<style scoped>
.layout-editor{overflow-wrap:anywhere}
.layout-editor p{color:var(--secondary);font-size:12px;line-height:1.75}
.layout-editor .alert,.binding small{background:#fff6e8;color:#924617;border:1px solid #f1dfc7;padding:7px 10px;border-radius:7px}
.layout-editor .alert{margin-top:8px}
.controls,.binding,.book,details{margin-top:12px}
.controls{margin-bottom:8px}
.controls .count-pill{background:#edf2ef;color:var(--secondary);border-radius:99px;padding:3px 9px;font-weight:500}
.controls .views button{flex:auto;padding:0 12px}
.layout-editor details{padding:8px 12px;background:#f5f9f7;border:var(--edge);border-radius:8px;font-size:12px}
.layout-editor summary{color:var(--green);font-weight:600}
.binding,.mapped{display:flex;gap:9px;flex-wrap:wrap;align-items:center}
.binding{align-items:end;padding:12px 14px;background:white;border:1px solid var(--accent-border);border-radius:9px;box-shadow:0 3px 10px rgba(16,32,25,.06)}
.binding b{color:var(--green);padding:6px 0}
.binding label{display:grid;gap:4px;flex:1 1 110px;min-width:0;font-size:12px;color:var(--secondary)}
.binding select,.binding button{height:32px;min-width:0;color:var(--ink)}
.binding button:not(.link){background:var(--green);border-color:var(--green);color:white}
.binding button:not(.link):hover{background:var(--hover)}
.mapped{border-top:var(--edge);justify-content:space-between;padding:6px 0;margin-top:6px}
</style>
