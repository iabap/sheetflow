<script setup>
import {computed,inject,nextTick,onMounted,ref,shallowRef,watch} from 'vue'
import {api} from './api.js'
import {useApiActions} from './useApiActions.js'
import FlowIcon from './FlowIcon.vue'
import WorkbookPreview from './WorkbookPreview.vue'

const props=defineProps({grants:Object})
const emit=defineEmits(['unauthorized','dirty'])
const handoff=inject('flowHandoff')
const {busy,error,run}=useApiActions(emit)
const codes=ref([]),code=ref(''),templates=shallowRef([]),selected=shallowRef(null)
const groups=ref([]),over=ref(-1),result=shallowRef(null),preview=ref(null)
const alert=ref(null)
watch(error,()=>alert.value?.scrollIntoView({block:'nearest'}),{flush:'post'})
const publisher=computed(()=>props.grants.publishers.includes(code.value))
const directory=computed(()=>{
  // The server orders versions newest first within each name.
  const grouped=new Map()
  for(const t of templates.value){
    if(!grouped.has(t.name))grouped.set(t.name,[])
    grouped.get(t.name).push(t)
  }
  return grouped
})
const versions=computed(()=>directory.value.get(selected.value?.name)||[])
const files=computed(()=>groups.value.flat())
const ready=computed(()=>groups.value.length>0&&groups.value.every(group=>group.length))
const requirement=s=>(s.sheet||'第一张表')+' · 第 '+s.header+' 行表头'
const size=f=>f.size>=1048576?(f.size/1048576).toFixed(1)+' MB':Math.ceil(f.size/1024)+' KB'
function invalidate(){
  result.value=null
  error.value=''
  over.value=-1
}
function select(template){
  selected.value=template
  groups.value=template?.sources.map(()=>[])||[]
  invalidate()
}
async function open(subject,id){
  code.value=subject
  templates.value=[]
  select(null)
  templates.value=await api.runnableFlows(subject)
  if(!templates.value.length&&!id)return
  const template=id?templates.value.find(t=>t.id===id):templates.value[0]
  if(!template)throw Error('未找到该模板版本，请重新选择。')
  select(template)
}
onMounted(()=>run('load',async()=>{
  const target=handoff.takeRunner()
  const allowed=new Set([...props.grants.operators,...props.grants.publishers])
  codes.value=(await api.profiles()).map(p=>p.subjectCode).filter(c=>allowed.has(c))
  if(codes.value.length)await open(target?.code||codes.value[0],target?.id)
}))
function append(i,list){
  over.value=-1
  if(busy.value||!list.length)return
  const incoming=Array.from(list)
  if(incoming.some(f=>!f.size||f.size>5*1024*1024||!/[.]xlsx$/i.test(f.name))){
    error.value='请选择每份不超过 5 MB 的非空 .xlsx 文件。'
    return
  }
  const all=[...files.value,...incoming]
  if(all.length>32||all.reduce((sum,f)=>sum+f.size,0)>15*1024*1024){
    error.value='一次最多上传 32 份文件，合计不超过 15 MB。'
    return
  }
  groups.value[i].push(...incoming)
  invalidate()
}
function form(){
  const body=new FormData()
  body.set('code',code.value)
  groups.value.forEach((group,i)=>group.forEach(f=>body.append('source'+i,f)))
  return body
}
function trial(index=0){
  return run('trial',async()=>{
    const body=form()
    body.set('previewIndex',index)
    const data=await api.runFlowTrial(selected.value.id,body)
    if(data.error||!data.workbook)throw Error(data.error||'未能生成预览，请核对数据文件。')
    result.value=data
    await nextTick()
    preview.value?.scrollIntoView({block:'start'})
  })
}
function changePreview(event){
  const index=Number(event.target.value)
  event.target.value=String(result.value.index)
  trial(index)
}
</script>

<template>
<section class="runner studio panel" :aria-busy="!!busy">
  <aside class="directory">
    <div class="rail">
      <div class="line">
        <h2><FlowIcon name="sources"/>已保存模板</h2>
        <select v-if="codes.length>1" aria-label="运行主体" :disabled="!!busy" :value="code"
          @change="run('load',()=>open($event.target.value))">
          <option v-for="c in codes" :key="c">{{c}}</option>
        </select>
      </div>
      <div class="entries" :inert="!!busy">
        <button class="entry" v-for="[name,[latest]] in directory" :key="name"
          :aria-pressed="selected?.name===name" @click="selected?.name!==name&&select(latest)">
          <span class="line"><strong>{{name}}</strong><span class="pill">v{{latest.revision}}</span></span>
          <small>{{latest.sources.length}} 份数据 · {{latest.hasLayout?'自定义版式':latest.outputCount+' 张表'}} · {{latest.split?'批量打包':'单一工作簿'}}</small>
        </button>
      </div>
      <button class="link" v-if="publisher" :disabled="!!busy" @click="handoff.toStudio({code})">＋ 前往设计新模板</button>
    </div>
  </aside>
  <div v-if="!selected" class="intro">
    <p v-if="busy" role="status">正在读取模板…</p>
    <p v-else-if="error" class="problem" role="alert">{{error}}</p>
    <template v-else>
      <FlowIcon name="sources"/>
      <h1>还没有已保存的模板</h1>
      <p>在「Excel 合成」中设计并保存模板后，就可以在这里每次直接拖入新数据，一键生成结果。</p>
      <button v-if="publisher" class="primary" @click="handoff.toStudio({code})">前往 Excel 合成创建模板</button>
    </template>
  </div>
  <div class="stage" v-else :key="selected.id">
    <header>
      <div class="line">
        <div class="cluster">
          <h1>{{selected.name}}</h1>
          <select v-if="versions.length>1" :disabled="!!busy" aria-label="模板版本" :value="selected.id"
            @change="select(versions.find(t=>t.id===Number($event.target.value)))">
            <option v-for="t in versions" :key="t.id" :value="t.id">v{{t.revision}}</option>
          </select>
          <span v-else class="pill">v{{selected.revision}}</span>
        </div>
        <div class="cluster">
          <button v-if="selected.hasLayout" :disabled="!!busy" @click="run('layout',()=>api.runFlowLayout(selected.id,code))"><FlowIcon name="download"/>下载参考版式</button>
          <button v-if="publisher" :disabled="!!busy" @click="handoff.toStudio({code,id:selected.id})"><FlowIcon name="edit"/>在设计台编辑</button>
        </div>
      </div>
      <div class="cluster badges">
        <span>{{selected.sources.length}} 个数据源</span><span>{{selected.stepCount}} 步自动加工</span>
        <span>{{selected.split?'按「'+selected.splitField+'」分文件':'单一工作簿'}}</span>
      </div>
      <details>
        <summary>查看模板说明与输入要求</summary>
        <p v-if="selected.instructions" class="instructions">{{selected.instructions}}</p>
        <p>共 {{selected.stepCount}} 步自动加工</p>
        <p v-for="s in selected.sources" :key="s.name">{{s.name}} · {{requirement(s)}}</p>
      </details>
    </header>

    <section class="card">
      <div class="line">
        <h2><span class="number">1</span>上传本期数据文件</h2>
        <small>每份 ≤ 5 MB · 合计 ≤ 15 MB</small>
      </div>
      <div class="slots" :inert="!!busy">
        <div v-for="(s,i) in selected.sources" :key="s.name" class="slot">
          <div class="cluster">
            <span class="pill">{{String(i+1).padStart(2,'0')}}</span>
            <strong>{{s.name}}</strong><small>{{requirement(s)}}</small>
          </div>
          <label class="zone" :class="{over:over===i,filled:groups[i].length}"
            @dragover.prevent="over=i" @dragleave="over=-1" @drop.prevent="append(i,$event.dataTransfer.files)">
            <input class="sr-file" type="file" accept=".xlsx" multiple :aria-label="'上传 '+s.name"
              @change="append(i,$event.target.files);$event.target.value=''">
            <FlowIcon name="download"/>{{groups[i].length?'继续添加同结构文件':'选择或拖入 .xlsx 文件'}}
          </label>
          <div class="file" v-for="(file,j) in groups[i]" :key="j">
            <FlowIcon name="sources"/><span>{{file.name}}</span><small>{{size(file)}}</small>
            <button class="link" :aria-label="'移除 '+file.name" @click="groups[i].splice(j,1);invalidate()">移除</button>
          </div>
        </div>
      </div>
      <div class="line">
        <small>{{files.length?'已选 '+files.length+' 份文件':'同一数据源可追加多份表头相同的文件'}}</small>
        <div class="cluster">
          <button v-if="files.length" class="link" :disabled="!!busy" @click="select(selected)">清空文件</button>
          <button class="primary" :disabled="!!busy||!ready" @click="trial()"><FlowIcon name="trial"/>{{busy==='trial'?'试算中…':'开始试算并预览'}}</button>
        </div>
      </div>
    </section>
    <p ref="alert" v-if="error" class="problem" role="alert">{{error}}</p>

    <section ref="preview" v-if="result" class="card results">
      <div class="line">
        <div class="cluster">
          <h2><span class="number">2</span>生成结果与预览</h2>
          <span class="success" role="status">试算通过 · 共 {{selected.split?result.files.length+' 份文件':result.workbook.sheets.length+' 张工作表'}}</span>
        </div>
        <button class="primary" :disabled="!!busy" @click="run('export',()=>api.runFlowExport(selected.id,form()))">
          <FlowIcon name="download"/>{{busy==='export'?'正在生成…':selected.split?'导出 ZIP':'导出 Excel'}}
        </button>
      </div>
      <div v-if="selected.split" class="picker">
        <div class="cluster">
          <label for="run-preview">预览文件</label>
          <select id="run-preview" aria-label="预览生成文件" :value="result.index" :disabled="!!busy" @change="changePreview">
            <option v-for="(f,i) in result.files" :value="i" :key="f.name">{{f.name}}</option>
          </select>
          <details>
            <summary>查看全部文件</summary>
            <ol class="manifest"><li v-for="f in result.files" :key="f.name">{{f.name}}</li></ol>
          </details>
        </div>
      </div>
      <WorkbookPreview :result="result.workbook"/>
      <details>
        <summary>查看加工步骤行数核对</summary>
        <div class="counts" v-for="s in result.stages" :key="s.name">
          <div class="line"><strong>{{s.name}}</strong><span>{{s.count}} 行</span></div>
          <p v-for="note in s.notes" :key="note">{{note}}</p>
        </div>
      </details>
    </section>
  </div>
</section>
</template>

<style src="./flow.css"></style>
<style scoped>
.runner{display:grid;grid-template-columns:272px minmax(0,1fr);min-height:560px;overflow-wrap:anywhere}
.directory{background:#f9fbfa;padding:21px 12px;border-right:var(--edge);border-radius:12px 0 0 12px;min-width:0}
.line,.cluster,.runner h2,.runner button:not(.entry),.file,.zone{display:flex;align-items:center;gap:8px}
.line,.cluster{flex-wrap:wrap;min-width:0}
.line{justify-content:space-between}
.rail{position:sticky;top:66px}
.rail>.line{padding:0 8px 14px}
.directory h2 svg,.file svg{color:var(--green);flex:none}
.runner select,.runner button:not(.entry,.primary,.link){height:32px;max-width:100%;font-size:12px;color:var(--secondary)}
.runner select{min-width:0;text-overflow:ellipsis}
.directory select{max-width:112px}
.entries{max-height:calc(100vh - 212px);overflow:auto;scrollbar-width:thin;scrollbar-color:#bfcdc6 transparent}
.directory .entry{display:block;width:100%;height:auto;text-align:left;border:0;background:transparent;padding:12px 13px;margin-bottom:4px;border-radius:8px}
.directory .entry:hover{background:#edf3ef}
.directory .entry[aria-pressed=true]{background:var(--soft);box-shadow:inset 3px 0 var(--green);color:var(--green)}
.entry strong,.slot strong{font-size:13.5px;font-weight:600}
.entry small{display:block;margin-top:4px;font-size:11.5px;color:var(--secondary)}
.rail>.link{margin:14px 0 0 4px}
.pill,.badges span,.success{border-radius:6px;background:#edf2ef;color:var(--secondary);padding:3px 8px;font-size:12px}
.pill{border-radius:99px;font-size:11px;font-weight:600;padding:2px 8px}
.entry[aria-pressed=true] .pill{color:var(--green);background:white}
.intro{display:grid;place-content:center;justify-items:center;gap:14px;padding:32px;text-align:center}
.intro svg{width:34px;height:34px;color:var(--green)}
.intro p{max-width:350px;color:var(--secondary)}
.stage{padding:24px clamp(16px,2.5vw,40px) 32px;min-width:0}
.stage h1{font-size:21px}
.badges{margin:10px 0 12px}
.runner details{font-size:12px;color:var(--secondary)}
.runner summary{cursor:pointer;width:fit-content}
.runner summary:hover{color:var(--green)}
.instructions{white-space:pre-wrap;line-height:1.8}
.card{padding:20px 22px;margin-top:20px;border:var(--edge);border-radius:12px;box-shadow:0 2px 6px #10201906}
.number{display:grid;place-items:center;width:22px;height:22px;border-radius:7px;background:var(--soft);color:var(--green);font-size:13px}
.slots{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,max(290px,45%)),1fr));gap:20px;margin:22px 0}
.slot{min-width:0}
.slot small{margin-left:auto}
.zone{position:relative;justify-content:center;flex-direction:column;cursor:pointer;color:var(--green);font-weight:500;
  border:1px dashed #acc8b9;background:#f8fbf9;border-radius:9px;min-height:108px;margin-top:10px;
  transition:background .15s,border-color .15s}
.zone svg{transform:rotate(180deg);width:21px;height:21px;pointer-events:none}
.zone:hover,.zone.over,.zone:focus-within{background:var(--soft);border-color:var(--green)}
.zone:focus-within{outline:2px solid var(--focus);outline-offset:2px}
.zone.filled{min-height:52px;flex-direction:row;font-size:12px}
.zone.filled svg{width:16px;height:16px}
.file{margin-top:7px;border-radius:7px;background:var(--bg-subtle);padding:6px 9px;font-size:12px}
.file small,.file button{white-space:nowrap}
.runner button.primary{padding-inline:16px}
.runner .problem{border:1px solid #f2d7ca;border-radius:8px;padding:11px 14px}
.results,.problem{scroll-margin-top:60px}
.success{border-radius:99px;background:var(--soft);color:var(--green);font-weight:550}
.results>.line{margin-bottom:16px}
.picker{margin-bottom:14px;color:var(--secondary)}
.picker details{margin:0}
.picker details[open]{flex-basis:100%}
.manifest{max-height:170px;overflow:auto;line-height:2;margin:8px 0;background:var(--bg-subtle);border-radius:6px;padding-block:6px}
.results>details{margin-top:16px}
.counts{border-top:var(--edge);margin-top:8px;padding:8px 0 0}
@media(max-width:900px){
  .runner{grid-template-columns:minmax(0,1fr);align-content:start}
  .directory{padding:14px;border-radius:12px 12px 0 0;border:0;border-bottom:var(--edge)}
  .rail>.line{padding:0 0 10px}
  .rail{position:static}
  .entries{max-height:212px}
  .rail>.link{margin:4px 0 0}
  .stage{padding:18px 14px}
  .card{padding:16px 13px;margin-top:16px}
  .results,.problem{scroll-margin-top:132px}
}
@media(max-width:540px){
  .stage h1{font-size:18px}
  .slot small{margin-left:0}
  .file small{margin-left:auto}
  .slot>.cluster small{flex-basis:100%}
  .slots{margin:16px 0}
  .cluster{gap:6px}
  .card>.line>.cluster:last-child{margin-left:auto}
  .badges span{padding:3px 6px}
  .picker select{width:100%}
}
</style>
