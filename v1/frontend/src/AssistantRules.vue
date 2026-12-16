<script setup>
import {computed,ref,nextTick} from 'vue'
import FlowIcon from './FlowIcon.vue'
import {changeSet,effectiveRules,keyOf,sameTarget,titleFor} from './assistantReview.js'
import {noteText,ruleGroups} from './ruleOutline.js'
import {ruleText} from './ruleText.js'
const props=defineProps({plan:Object,draft:Object,notes:Array,locks:Array,lockedNotes:Array,disabled:Boolean,ideas:Array,sheets:Array,suggested:Boolean})
const emit=defineEmits(['locate','request','lock','note','pin','adjust'])
const filter=ref(''),editing=ref(null),text=ref(''),editor=ref(null),showAll=ref(false)
const changes=computed(()=>changeSet(props.draft,props.plan))
const pending=computed(()=>new Map(changes.value.map(c=>[keyOf(c),c.action])))
const query=computed(()=>filter.value.trim().toLowerCase())
const matches=(...values)=>!query.value||values.some(v=>v?.toLowerCase().includes(query.value))
const answers=computed(()=>props.notes.map((n,index)=>({...noteText(n,props.plan.sources.map(s=>s.name),props.sheets),index})))
const matchingNotes=computed(()=>answers.value.filter(n=>matches(n.raw,n.text,n.topic)))
const notesShown=computed(()=>showAll.value||query.value?matchingNotes.value:matchingNotes.value.slice(0,4))
const rules=computed(()=>effectiveRules(props.plan).map(rule=>({rule,...ruleText(rule,props.plan)})))
const groups=computed(()=>ruleGroups(rules.value,props.plan,props.sheets).map(group=>{
  const items=group.items.filter(({rule,title,summary,details})=>
    matches(group.label,rule.title,rule.text,title,summary,...details))
  return {...group,items,locked:items.filter(i=>pinned(i.rule)).length}
}).filter(g=>g.items.length))
const removed=computed(()=>changes.value.filter(c=>c.action==='移除'&&matches(titleFor(c))))
const pinned=r=>props.locks.some(k=>sameTarget(r,k))
const ideas=computed(()=>[...new Set((props.ideas||[]).filter(t=>typeof t==='string').map(t=>t.trim())
  .filter(t=>t&&t.length<=240&&!answers.value.some(n=>n.raw===t||n.answer===t)&&matches(t)))])
const canAdd=computed(()=>!props.disabled&&!editing.value&&props.notes.length<20)
async function edit(record={index:-1,answer:''}){
  editing.value=record
  text.value=record.answer
  filter.value=''
  await nextTick()
  editor.value?.focus()
}
function save(){
  const n=editing.value
  if(!n||!text.value.trim()||props.disabled)return
  const value=n.question?n.question+' '+text.value.trim():text.value.trim()
  if(n.index<0&&props.notes.length>=4)showAll.value=true
  emit('note',n.index,value)
  editing.value=null
}
</script>
<template>
  <section class="rules-pane" aria-label="处理规则">
    <div class="find" v-if="rules.length+notes.length>6||filter">
      <input v-model="filter" type="search" aria-label="查找规则" placeholder="查找要求、表名、字段或单元格" :disabled="!!editing">
    </div>
    <section v-if="!query||notesShown.length" class="requirements">
      <header>
        <h3>{{notes.length?'已确认的要求':'给助手的要求'}} <small v-if="notes.length">{{matchingNotes.length}} 条</small></h3>
        <button type="button" class="link" :disabled="!canAdd" @click="edit()">＋ 添加要求</button>
      </header>
      <p class="hint">{{notes.length>=20?'已满 20 条，可编辑或移除已有要求。':'助手下次生成时会参考。编辑文字不会直接改表格。'}}</p>
      <form v-if="editing" class="note-editor" @submit.prevent="save">
        <label for="rule-note">{{editing.question|| (editing.index<0?'添加要求':'编辑要求')}}</label>
        <textarea id="rule-note" v-model="text" ref="editor" :disabled="disabled" rows="3" :maxlength="Math.max(240,editing.answer.length)" aria-label="要求内容"
          placeholder="例如，按客户编号分文件，跳过编号为空的行" @keydown.esc="editing=null"/>
        <div class="tools">
          <button class="primary" :disabled="disabled||!text.trim()">保存要求</button>
          <button class="link" type="button" @click="editing=null">取消</button>
        </div>
      </form>
      <details class="rule note" v-for="n in notesShown" :key="n.raw">
        <summary>
          <span v-if="n.topic||lockedNotes.includes(n.raw)" class="topic">{{n.topic}} <em v-if="lockedNotes.includes(n.raw)">已固定</em></span>
          <span class="answer">{{n.text}}</span>
        </summary>
        <div class="expanded">
          <p v-if="n.question" class="hint">原问题　{{n.question}}</p>
          <p v-if="lockedNotes.includes(n.raw)" class="hint">已防止误改，助手会优先参考这条要求。</p>
          <div class="tools">
            <button class="link" :disabled="disabled||!!editing" @click="emit('adjust',n.question?n.question+'\n我的回答是“'+n.answer+'”。':n.answer)">让助手调整</button>
            <button class="link" :disabled="disabled||!!editing||lockedNotes.includes(n.raw)" @click="edit(n)">编辑</button>
            <button class="link" :disabled="disabled||!!editing||lockedNotes.includes(n.raw)" @click="emit('note',n.index,'')">移除</button>
            <button class="link" :disabled="disabled||!!editing" :aria-pressed="lockedNotes.includes(n.raw)" @click="emit('pin',n.raw)">{{lockedNotes.includes(n.raw)?'取消固定':'固定'}}</button>
          </div>
        </div>
      </details>
      <button v-if="!query&&notes.length>4" class="link" @click="showAll=!showAll">{{showAll?'收起部分要求':'查看其余 '+(notes.length-4)+' 条要求'}}</button>
    </section>

    <section v-if="!query||groups.length||removed.length" class="execution">
      <header><h3>{{suggested?'助手建议的设置':'当前模板的设置'}}</h3>
        <small v-if="suggested" class="change">尚未应用</small>
      </header>
      <p v-if="groups.length" class="hint">展开查看具体做法，点选单项可定位、修改或锁定。</p>
      <p v-else-if="!query" class="hint">设置分文件、加工步骤或填表位置后，可在这里查看。</p>
      <details v-if="removed.length" class="removed change" :open="!!query">
        <summary>应用后将移除 {{removed.length}} 项设置</summary>
        <div v-for="c in removed" :key="keyOf(c)">{{titleFor(c)}}</div>
      </details>
      <details v-for="g in groups" :key="g.id" class="rule-group" :data-group="g.id" :open="!!query">
        <summary>
          <FlowIcon :name="g.icon"/>
          <span class="group-label">{{g.label}}</span>
          <small>{{g.items.length}} {{g.unit}}</small>
          <span class="brief"><em v-if="g.locked">已锁 {{g.locked}} 项　</em>{{g.hint}}</span>
        </summary>
        <p class="hint" v-if="g.id==='outputs'&&sheets.length">这里可查看加工结果。导出时按上方各工作表的填表位置写入模板。</p>
        <details class="rule setting" v-for="entry in g.items" :key="keyOf(entry.rule)" :open="!!query&&matches(...entry.details)&&!matches(entry.title,entry.summary)">
          <summary>
            <strong>{{entry.position?entry.position+'. ':''}}{{entry.rule.cell||entry.title}}</strong>
            <em v-if="pinned(entry.rule)">已锁定</em>
            <small class="change" v-if="pending.has(keyOf(entry.rule))">{{pending.get(keyOf(entry.rule))}}</small>
            <span class="answer">{{entry.summary}}</span>
          </summary>
          <div class="expanded">
            <p v-for="(line,i) in entry.details" :key="i">{{line}}</p>
            <p class="hint" v-if="pinned(entry.rule)">助手不能改动此项及其取数范围。你仍可手动编辑。{{pending.has(keyOf(entry.rule))?'应用方案后锁定生效。':''}}</p>
            <div class="tools">
              <button class="link" :disabled="disabled" :aria-label="'定位'+entry.rule.title" @click="emit('locate',entry.rule)">定位</button>
              <button class="link" :disabled="disabled||pinned(entry.rule)||!!editing" :aria-label="'修改'+entry.rule.title" @click="emit('request',entry.rule,false)">修改</button>
              <button class="link" v-if="entry.rule.type!=='pattern'" :disabled="disabled||pinned(entry.rule)||!!editing" :aria-label="'申请移除'+entry.rule.title" @click="emit('request',entry.rule,true)">移除</button>
              <button class="link" :disabled="disabled" :aria-label="(pinned(entry.rule)?'解锁':'锁定')+entry.rule.title" :aria-pressed="pinned(entry.rule)" @click="emit('lock',entry.rule)">{{pinned(entry.rule)?'解锁':'锁定'}}</button>
            </div>
          </div>
        </details>
      </details>
    </section>
    <details v-if="ideas.length" class="ideas" :open="!!query">
      <summary>助手的补充建议 · {{ideas.length}} 条</summary>
      <div class="idea" v-for="idea in ideas" :key="idea">
        {{idea}} <button class="link" :disabled="!canAdd" @click="emit('note',-1,idea)">确认为要求</button>
      </div>
    </details>
    <p v-if="query&&!groups.length&&!removed.length&&!notesShown.length&&!ideas.length" class="hint">没有匹配的要求或设置。<button class="link" @click="filter=''">清除搜索</button></p>
  </section>
</template>
<style scoped>
.rules-pane{min-height:0;overflow:auto;overscroll-behavior:contain;padding:0 4px 14px;font-size:13px;line-height:1.55;flex:1;overflow-wrap:anywhere}
.find{position:sticky;top:0;z-index:1;background:#fbfdfc;padding:2px 0 8px}
.rules-pane input,.rules-pane textarea{width:100%;font:inherit;color:inherit;min-height:32px;border:1px solid #cfdcd5;border-radius:7px;background:white;padding:6px 10px}
.rules-pane textarea{resize:vertical;margin-top:6px}
.note-editor{margin:6px 0;padding:10px;border-radius:8px;background:var(--soft)}
header,.tools{display:flex;align-items:center;justify-content:space-between;gap:6px}
h3{font-size:14px;margin:0}
.hint,small,.topic,.brief,.expanded{color:var(--secondary);font-size:12px;font-weight:400}
.hint{margin:3px 0 6px}
small{white-space:nowrap;margin-left:4px;font-variant-numeric:tabular-nums}
.change{color:#915300;font-size:12px}
em{font-style:normal;font-size:12px;color:var(--green);font-weight:500}
.execution{margin-top:17px}
.execution:first-child{margin-top:6px}
summary{position:relative;cursor:pointer;list-style:none;padding:9px 20px 9px 1px}
summary::-webkit-details-marker{display:none}
summary:after{content:'';position:absolute;width:6px;height:6px;border-right:1.5px solid #587569;border-bottom:1.5px solid #587569;right:5px;top:calc(50% - 4px);transform:rotate(-45deg)}
details[open]>summary:after{transform:rotate(45deg)}
summary:hover{color:var(--green)}
.rule,.rule-group{border-bottom:var(--edge)}
.topic,.answer{display:block}
.topic{margin-bottom:2px;font-weight:500}
.rule:not([open]) .answer,.rule:not([open]) .topic,.rule-group:not([open]) .brief{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden}
.rule:not([open]) .topic,.rule-group:not([open]) .brief{-webkit-line-clamp:1}
.rule[open]>summary{color:var(--green);padding-bottom:4px}
.expanded{padding-bottom:7px}
.expanded p+p{margin-top:5px}
.tools{flex-wrap:wrap;justify-content:flex-start;gap:6px 14px;margin-top:5px}
.tools button:last-child{margin-left:auto}
.rules-pane button{height:auto;min-height:26px;font-size:12px;padding:2px 0}
.rules-pane button.primary{padding:3px 10px}
.rules-pane button:disabled{opacity:.5}
.ideas{color:var(--green);font-size:12px;margin-top:8px}
.removed{margin-bottom:5px}
.removed summary{padding-block:5px}
.idea{padding:5px 0;color:var(--secondary)}
.idea button{margin-left:6px}
.rule-group>summary{display:grid;align-items:center;grid-template-columns:18px 1fr auto;gap:2px 6px;padding-block:11px}
.rule-group svg{color:var(--green)}
.group-label{font-weight:550}
.brief{grid-column:2/-1;min-width:0}
.rule-group[open] .brief{display:none}
.rule-group[open]>.setting{margin:0 0 0 7px;border-left:2px solid #d9e8e0;padding-left:12px}
.setting:last-child{border-bottom:0}
.setting .answer{margin-top:2px}
.setting em{margin-left:5px}
.rule-group .setting .change{margin-left:8px;font-size:11px;color:#706346}
</style>
