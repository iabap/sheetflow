<script setup>
import {computed,ref} from 'vue'
import {changeSet,effectiveRules,keyOf,sameTarget,titleFor} from './assistantReview.js'
const props=defineProps({plan:Object,draft:Object,notes:Array,locks:Array,lockedNotes:Array,disabled:Boolean,ideas:Array})
const emit=defineEmits(['locate','request','lock','note','pin'])
const filter=ref(''),editing=ref(null),text=ref('')
const changes=computed(()=>changeSet(props.draft,props.plan))
const pending=computed(()=>new Map(changes.value.map(c=>[keyOf(c),c.action])))
const rules=computed(()=>effectiveRules(props.plan))
const sections=computed(()=>{
  const matches=rules.value.filter(r=>(r.title+' '+r.text).toLowerCase().includes(filter.value.trim().toLowerCase()))
  return [['生成文件',['split','pattern']],['加工步骤',['step']],['工作表与标注',['output','binding']]]
    .map(([label,types])=>({label,items:matches.filter(r=>types.includes(r.type))})).filter(g=>g.items.length)
})
const pinned=r=>props.locks.some(k=>sameTarget(r,k))
const ideas=computed(()=>[...new Set((props.ideas||[]).filter(t=>typeof t==='string').map(t=>t.trim()).filter(t=>t&&t.length<=240&&!props.notes.includes(t)))])
function edit(i,value=''){editing.value=i;text.value=value}
function save(){
  if(!text.value.trim())return
  emit('note',editing.value,text.value.trim())
  editing.value=null
}
</script>
<template>
  <section class="rules-pane" aria-label="业务规则列表">
    <header><b>已确认口径 · {{notes.length}}</b><button type="button" class="link" :disabled="disabled||notes.length>=20" @click="edit(-1)">＋ 补充口径</button></header>
    <p class="hint">口径随模板保存，锁定后会提醒助手遵循。要固定计算结果，请锁定对应的执行规则。</p>
    <div v-for="(note,i) in notes" :key="note" class="rule">
      <span>{{note}}</span>
      <div class="tools">
        <button class="link" :disabled="disabled||lockedNotes.includes(note)" @click="edit(i,note)">编辑</button>
        <button class="link" :disabled="disabled||lockedNotes.includes(note)" @click="emit('note',i,'')">移除</button>
        <button class="link" :disabled="disabled" :aria-pressed="lockedNotes.includes(note)" @click="emit('pin',note)">{{lockedNotes.includes(note)?'已锁定 · 解锁':'锁定'}}</button>
      </div>
    </div>
    <div v-if="editing!==null" class="note-editor">
      <textarea v-model="text" rows="3" maxlength="240" aria-label="业务口径" placeholder="写下要长期遵守的规则" @keydown.esc="editing=null"/>
      <div class="tools"><button :disabled="disabled||!text.trim()" class="primary" @click="save">保存口径</button><button class="link" @click="editing=null">取消</button></div>
    </div>
    <details v-if="ideas.length" class="ideas">
      <summary>助手整理的口径 · {{ideas.length}} 项待确认</summary>
      <div class="rule" v-for="idea in ideas" :key="idea">
        {{idea}} <button class="link" :disabled="disabled||notes.length>=20" @click="emit('note',-1,idea)">加入已确认口径</button>
      </div>
    </details>
    <header class="section"><b>执行规则 · {{rules.length}}</b><small v-if="locks.length">已锁定 {{locks.length}} 项</small></header>
    <p class="hint">根据当前方案生成。锁定后，助手无法修改该配置及其上游步骤。待应用规则的锁定随方案一起生效。手动编辑仍可用。</p>
    <input v-if="rules.length>6" v-model="filter" type="search" aria-label="查找规则" placeholder="查找步骤、表名或单元格">
    <p v-if="!sections.length" class="hint">{{filter?'没有匹配的规则':'添加加工步骤或设置分文件后，规则会出现在这里。'}}</p>
    <div v-for="c in changes.filter(c=>c.action==='移除')" :key="keyOf(c)" class="removed">待移除 · {{titleFor(c)}}</div>
    <details v-for="g in sections" :key="g.label" :open="!!filter||g.label!=='工作表与标注'||g.items.length<5">
      <summary>{{g.label}} · {{g.items.length}}</summary>
      <div class="rule" v-for="r in g.items" :key="keyOf(r)">
        <header><strong>{{r.title}}</strong><small v-if="pending.has(keyOf(r))">待{{pending.get(keyOf(r))}}</small></header>
        <div>{{r.text}}</div>
        <div class="tools">
          <button class="link" :disabled="disabled" :aria-label="'定位'+r.title" @click="emit('locate',r)">定位</button>
          <button class="link" :disabled="disabled||pinned(r)" :aria-label="'修改'+r.title" @click="emit('request',r,false)">修改</button>
          <button class="link" v-if="r.type!=='pattern'" :disabled="disabled||pinned(r)" :aria-label="'申请移除'+r.title" @click="emit('request',r,true)">移除</button>
          <button class="link" :disabled="disabled" :aria-label="(pinned(r)?'解锁':'锁定')+r.title" :aria-pressed="pinned(r)" @click="emit('lock',r)">{{pinned(r)?'已锁定 · 解锁':'锁定'}}</button>
        </div>
      </div>
    </details>
  </section>
</template>
<style scoped>
.rules-pane{min-height:0;overflow-y:auto;padding:2px 4px 14px;font-size:13px;line-height:1.55;flex:1}
header,.tools{display:flex;align-items:center;justify-content:space-between;gap:4px}
header strong{min-width:0;overflow-wrap:anywhere}
.hint{margin:5px 0 9px;color:var(--secondary);font-size:12px}
.section{margin-top:16px}
small,.removed{font-size:12px;color:#815000;flex:none}
details{margin:9px 0}
summary{cursor:pointer;background:var(--soft);color:var(--green);font-weight:600;padding:7px 9px;border-radius:6px}
.rule{padding:9px 2px 6px;border-bottom:var(--edge);overflow-wrap:anywhere}
.rule header{margin-bottom:4px}
.tools{justify-content:flex-start;margin-top:5px}
.tools button:last-child{margin-left:auto}
.rules-pane button{height:auto;min-height:26px;font-size:12px;padding:2px 6px}
.rules-pane button[aria-pressed=true]{background:#e1f4e9}
.rules-pane input,.rules-pane textarea{width:100%;font:inherit;min-height:32px}
</style>
