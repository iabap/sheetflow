<script setup>
import {computed,ref,watch} from 'vue'
import FlowIcon from './FlowIcon.vue'
import {operations} from './flow.js'
import {stepTree} from './stepTree.js'

const props=defineProps({
  plan:Object,groups:Array,result:Object,section:String,index:Number,
  editing:Boolean,changes:Array,pending:Boolean
})
const emit=defineEmits(['select','add'])
const tree=ref(null)
const rows=computed(()=>stepTree(props.plan,props.editing?props.section:null,props.index))
const depth=computed(()=>Math.max(1,...rows.value.map(r=>r.depth)))
const items=computed(()=>{
  const counts=new Map(props.result?.stages?.map(s=>[s.name,s.count]))
  return rows.value.map(node=>{
    const {key,name,index,inputs,op,number}=node
    const source=key==='sources'
    const fileCount=source?props.groups?.[index]?.length||0:0
    const type=source?'source':'step'
    const action=props.changes?.find(c=>c.name===name&&c.type===type)?.action
    const change=action?(props.pending?'拟':'已')+action:''
    const done=counts.has(name)
    const failed=!done&&props.result?.error?.startsWith(name+' · ')
    const problem=node.issue||(failed?'试算异常':source&&!fileCount&&!done?'待上传':'')
    const files=fileCount+' 份文件'
    const status=problem||(done?counts.get(name)+' 行':source?files:'待试算')
    const origin=inputs.map(s=>s||'未选择').join(' ＋ ')
    const subtitle=source&&fileCount>1&&done?files
      :node.issue?origin
      :node.fork&&depth.value>3?'取自 '+origin:''
    const label=[number,name||'未命名',source&&status!==files?files:operations[op],
      status,change&&'助手'+change].filter(Boolean).join(' · ')
    return {...node,source,problem,status,subtitle,change,label,origin}
  })
})
function addStep(event){
  const select=event.target
  if(select.value)emit('add','steps',select.value)
  select.value=''
}
// Selection can also come from a graph node or a workbook cell. Move only
// the outline scrollbar, leaving the current worksheet or editor in view.
watch(()=>rows.value.find(r=>r.active),active=>{
  if(!active)return
  const outline=tree.value?.closest('.outline')
  const button=tree.value?.querySelector('[aria-pressed="true"]')
  if(!outline||!button)return
  const box=outline.getBoundingClientRect(),target=button.getBoundingClientRect()
  if(target.bottom>box.bottom)outline.scrollTop+=target.bottom-box.bottom+6
  else if(target.top<box.top)outline.scrollTop+=target.top-box.top-6
},{flush:'post'})
</script>
<template>
  <section ref="tree" class="step-tree" aria-label="数据源与加工步骤"
    :style="{'--indent':Math.min(17,40/depth)+'px'}">
    <div class="rail-head">
      <button class="link" aria-label="添加数据源" @click="emit('add','sources')">＋ 数据源</button>
      <select aria-label="添加加工步骤" value="" @change="addStep">
        <option value="">＋ 加工步骤</option>
        <option v-for="(title,op) in operations" :key="op" :value="op">{{title}}</option>
      </select>
    </div>
    <button v-for="n in items" :key="n.key+n.index" class="node"
      :class="{source:n.source,root:n.root,related:n.upstream||n.downstream,issue:n.problem}"
      :style="{'--depth':n.depth}" :aria-pressed="n.active" :aria-label="n.label"
      :aria-description="n.origin&&'输入 '+n.origin" :title="n.origin?n.label+' · 输入 '+n.origin:n.label"
      @click="emit('select',n.key,n.index)">
      <i v-for="lane in n.guides" :key="lane" aria-hidden="true" class="guide" :style="{'--lane':lane}"/>
      <i v-if="!n.root" aria-hidden="true" class="incoming" :class="{fork:n.fork}"/>
      <i v-if="n.continues" aria-hidden="true" class="outgoing"/>
      <span class="num"><FlowIcon v-if="n.source" name="sources"/><template v-else>{{n.number}}</template></span>
      <span class="label">
        <span class="name">{{n.name||'未命名'}}</span>
        <small v-if="n.inputs.length===2" class="merge">
          <span>{{n.inputs[0]||'未选择'}}</span>＋<span>{{n.inputs[1]||'未选择'}}</span>
        </small>
        <small v-else-if="n.subtitle">{{n.subtitle}}</small>
        <small v-if="n.change" class="change" :class="{pending}">助手{{n.change}}</small>
      </span>
      <small class="count">{{n.status}}</small>
    </button>
    <small v-if="!plan.steps.length" class="empty">按需添加加工步骤</small>
  </section>
</template>
<style scoped>
.step-tree .rail-head{padding:0 0 5px;gap:2px}
.step-tree .rail-head select{min-width:94px;max-width:100px}
.step-tree button.node{
  --axis:calc(17px + var(--depth) * var(--indent));
  --line:#c6d7cf;
  position:relative;min-height:34px;gap:7px;
  padding:5px 6px 5px calc(var(--axis) - 10px)
}
.step-tree .node+.root{margin-top:8px}
.step-tree .node .count{padding:0;background:transparent}
.step-tree .source{font-weight:600}
.step-tree .node .num{position:relative;color:var(--green)}
.step-tree .node .num:not(:has(svg)){
  border-radius:50%;background:#f9fbfa;border:1px solid #d6e1da;
  color:var(--secondary);font:500 10px ui-monospace,monospace
}
.step-tree .node.related,.step-tree .node[aria-pressed=true]{--line:#6fac91}
.step-tree .related .num:not(:has(svg)){color:var(--green);border-color:#9ac8b1;background:#f0faf4}
.step-tree .node[aria-pressed=true] .num:not(:has(svg)){background:var(--green);color:white;border-color:var(--green)}
.step-tree .node[aria-pressed=true] .count{color:var(--green);font-weight:600}
.step-tree .node .change{color:var(--green)}
.step-tree .node.issue .count,.step-tree .node .pending{color:#95530a}
.step-tree .label{min-width:0}
.step-tree .name{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden}
.step-tree .label small,.step-tree .merge span{font-weight:400;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.step-tree .label .merge{display:flex;gap:3px;color:var(--secondary)}
.step-tree .node i{
  position:absolute;left:var(--axis);top:0;bottom:0;
  border-left:1px solid var(--line);pointer-events:none
}
.step-tree .node .guide{left:calc(17px + var(--lane) * var(--indent));border-color:#c6d7cf}
.step-tree .node .outgoing{top:calc(50% + 9px)}
.step-tree .node .incoming{bottom:50%}
.step-tree .node .incoming.fork{
  left:calc(var(--axis) - var(--indent));width:var(--indent);
  border-bottom:1px solid var(--line);border-bottom-left-radius:6px
}
</style>
