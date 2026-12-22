<script setup>
import {computed,ref} from 'vue'
import {operations,description} from './flow.js'
const props=defineProps({plan:Object,layout:Object,result:Object})
const emit=defineEmits(['select','layout','add'])
const dragging=ref(null),message=ref('')
const graph=computed(()=>{
  const nodes=[],lookup=new Map(),levels=[]
  function node(key,i,title,inputs,caption){
    const parents=inputs.map(n=>lookup.get(n)).filter(Boolean)
    const level=key==='sources'?0:1+Math.max(0,...parents.map(p=>p.level))
    const stage=key==='outputs'?props.result?.outputs?.find(s=>s.name===title):
      key==='layout'?null:props.result?.stages?.find(s=>s.name===title)
    const item={key,i,title,parents,caption,level,stage}
    levels[level]??=[]
    levels[level].push(item)
    nodes.push(item)
    if(key==='steps'||key==='sources')lookup.set(title,item)
  }
  props.plan.sources.forEach((s,i)=>node('sources',i,s.name,[],'数据源'))
  props.plan.steps.forEach((s,i)=>node('steps',i,s.name,[s.input,s.right],(i+1)+' · '+operations[s.op]))
  if(props.layout)props.layout.book.sheets.forEach((s,i)=>{
    const marks=props.plan.bindings.filter(b=>b.sheet===s.name)
    node('layout',i,s.name,[...new Set(marks.map(b=>b.input))],'模板输出 · '+marks.length+' 处标注')
  })
  else props.plan.outputs.forEach((s,i)=>node('outputs',i,s.sheet,[s.input],'输出表'))
  const width=Math.max(...levels.map(a=>a.length),2)*218
  levels.forEach((level,y)=>level.forEach((n,x)=>{
    n.x=(width-218*level.length)/2+218*x+12
    n.y=y*144+24
  }))
  const paths=nodes.flatMap(n=>n.parents.map((p,k)=>{
    const x=p.x+97,y=p.y+86,end=n.x+194*(k+1)/(n.parents.length+1)
    // Each row is centered independently, so its gutters can shift by half a column.
    if(n.level-p.level>1){
      let path='M'+x+' '+y,side=x
      for(const level of levels.slice(p.level+1,n.level)){
        const obstacle=level.find(card=>side>=card.x&&side<=card.x+194)
        if(obstacle){
          side=side<obstacle.x+97?obstacle.x-12:obstacle.x+206
          path+=' V'+(obstacle.y-28)+' H'+side
        }
      }
      return path+' V'+(n.y-22)+' H'+end+' V'+n.y
    }
    return 'M'+x+' '+y+' C'+x+' '+(y+32)+' '+end+' '+(n.y-32)+' '+end+' '+n.y
  }))
  return {nodes,paths,width,height:levels.length*144+48}
})
function start(event,n){
  dragging.value=n;message.value=''
  event.dataTransfer.setData('text/plain',n.title)
}
function connect(n,port){
  const from=dragging.value
  dragging.value=null
  if(!from)return
  if(from.op){
    if(['sources','steps'].includes(n.key))emit('add',from.op,n.title)
    else message.value='请拖到数据源或加工步骤上。'
    return
  }
  if(n.key==='sources'||n.key==='layout'||from.key==='steps'&&n.key==='steps'&&from.i>=n.i){
    message.value='只能连接到后续步骤或输出表。模板取值请在标注中修改。';return
  }
  const target=props.plan[n.key][n.i]
  target[port]=from.title
  message.value='已连接「'+from.title+'」与「'+n.title+'」。请核对列名，重新试算。'
}
function edit(n){if(n.key==='layout')emit('layout');else emit('select',n.key,n.i)}
</script>
<template>
  <div class="intro">
    <h2>流程画布</h2>
    <p>把操作拖到数据源或步骤上继续加工。拖动一张表到下游卡片可更换输入，点击卡片可编辑规则。</p>
  </div>
  <div class="tools">
    <button v-for="(title,op) in operations" :key="op" draggable="true" @dragstart="start($event,{op,title})" @dragend="dragging=null" @click="emit('add',op)">{{title}}</button>
  </div>
  <p role="status" v-if="message">{{message}}</p>
  <div class="graph" :style="{'--diagram-height':graph.height+'px'}">
    <div class="diagram" :style="{width:graph.width+'px'}">
      <svg :width="graph.width" :height="graph.height" aria-hidden="true">
        <defs><marker id="arrow-flow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto"><path d="M0 0L10 5L0 10Z" fill="#6b9784"/></marker></defs>
        <path v-for="(d,i) in graph.paths" :key="i" :d="d" fill="none" stroke="#6b9784" stroke-width="1.5" marker-end="url(#arrow-flow)"/>
      </svg>
      <button v-for="n in graph.nodes" :key="n.key+n.i" :class="['card',n.key]" :style="{left:n.x+'px',top:n.y+'px'}"
        :draggable="['sources','steps'].includes(n.key)" :title="n.key==='steps'?description(plan.steps[n.i]):n.title"
        @click="edit(n)" @dragstart="start($event,n)" @dragend="dragging=null" @dragover.prevent @drop.prevent="connect(n,'input')">
        <small>{{n.caption}} <span v-if="n.stage">{{n.stage.count}} 行 · {{n.stage.fields.length}} 列</span></small>
        <strong>{{n.title}}</strong>
        <span v-if="n.key==='steps'&&['join','append','reconcile'].includes(plan.steps[n.i].op)" class="ports"><span>左表</span><span @dragover.prevent @drop.stop.prevent="connect(n,'right')">右表</span></span>
      </button>
    </div>
  </div>
</template>
<style scoped>
.intro{display:flex;gap:6px 14px;align-items:baseline;flex-wrap:wrap}
p{font-size:12px;color:var(--secondary)}
.tools{display:flex;flex-wrap:wrap;gap:6px;margin:10px 0;background:#f5f8f6;border:1px solid #e2eae5;border-radius:9px;padding:8px 10px}
.tools button{
  display:inline-flex;align-items:center;gap:5px;padding:0 8px;height:28px;
  font-size:12px;cursor:grab;border:var(--edge);border-radius:8px;box-shadow:0 1px 2px #1020190d
}
.tools button:before{content:'';width:8px;height:12px;background:radial-gradient(circle,#8ba197 1px,transparent 1.2px) 0 0/4px 4px}
.tools button:hover{background:white;border-color:#86bea0;color:var(--green);box-shadow:0 2px 5px #0f6b481c}
.graph{
  overflow:auto;min-height:420px;background:radial-gradient(#d8e1dc 1px,transparent 1px) 0 0/16px 16px,#fafcfb;
  border:var(--edge);border-radius:10px
}
.diagram{position:relative;margin:auto;height:var(--diagram-height)}
/* Fit a nearly visible last row without shrinking large workflows to illegible sizes. */
@media(min-width:1051px){
  .diagram{zoom:clamp(.92,calc((100vh - 276px) / var(--diagram-height)),1)}
}
.diagram svg{display:block}
.graph .card{
  --stripe:#829e93;--tag:#50695f;
  position:absolute;width:194px;height:86px;padding:8px 12px;display:grid;align-content:center;gap:4px;
  text-align:left;background:white;border:1px solid #c8d8d0;border-radius:10px;box-shadow:0 2px 6px rgba(16,32,25,.05);
  transition:transform .14s,border-color .14s,box-shadow .14s
}
.graph .card:before{content:'';position:absolute;inset:12px auto 12px 0;width:3px;background:var(--stripe);border-radius:0 4px 4px 0}
.graph button.sources{--stripe:var(--green);--tag:var(--green);background:#f0faf4;border-color:#b8dcc9}
.graph button.layout,.graph button.outputs{--stripe:#2563eb;--tag:#2059ad;background:#f0f6ff;border-color:#bdd1ed}
.card[draggable=true]{cursor:grab}
.graph .card:hover{border-color:var(--stripe);box-shadow:0 4px 12px rgba(16,32,25,.1);transform:translateY(-1px)}
.card small,.ports{display:flex;align-items:center;justify-content:space-between;font-size:11px;color:var(--tag)}
.card small span{white-space:nowrap;padding:1px 5px;background:#edf2ef;border-radius:99px;font-weight:550}
.card.sources small span{background:#dcf3e5}
.ports span{width:48%;text-align:center;border:1px dashed #bbcec5;border-radius:5px;background:#f7faf9}
.ports span:hover{border-color:var(--green);background:var(--soft);color:var(--green)}
.card strong{overflow:hidden;white-space:nowrap;text-overflow:ellipsis;font-size:14px;font-weight:600}
</style>
