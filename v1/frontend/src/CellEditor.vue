<script setup>
import {describeCell,groups} from './processing.js'
import {computed, inject, ref} from 'vue'
const props=defineProps({cell:Object, sheet:Object, change:Object, firstChange:Object, locked:Boolean})
const emit=defineEmits(['update'])
const input=ref(null)
const settings=inject('processing',null)
const trace=computed(()=>{
  const row=props.sheet.lines.find(line=>line.cells.includes(props.cell))
  const first=row?.cells[0]
  const band=first && props.firstChange?.role || first?.note.match(/items="(\w+)"/)?.[1]
  return describeCell(text.value,settings?.columns.value,settings?.rules.value,band)
})
const text=computed(()=>props.change?.text ?? props.cell.text)
const role=computed(()=>props.change?.role ?? (props.cell.note.includes('jx:area')?'area':props.cell.note.match(/items="(\w+)"/)?.[1] || (props.cell.note?'keep':'none')))
const end=computed(()=>props.change?.end ?? props.cell.note.match(/lastCell="(\w+)"/)?.[1] ?? '')
function update(patch){emit('update',{...props.change,...patch})}
function setRole(value){
  const lines=props.sheet.lines
  const r=Number(props.cell.address.match(/\d+/)[0])
  const row=value==='area'?lines.length:r
  const n=props.sheet.widths.length
  const col=(n>26?String.fromCharCode(64+Math.floor((n-1)/26)):'')+String.fromCharCode(65+(n-1)%26)
  update({role:value,end:value==='none'?null:col+row})
}
function insert(event){
  const key=event.target.value
  if(!key)return
  event.target.value=''
  const field='${'+key+'}'
  const {selectionStart:start,selectionEnd:stop}=input.value
  const old=text.value
  if(stop>start)update({text:old.slice(0,start)+field+old.slice(stop)})
  else if(/\$\{[^}]+\}/.test(old))update({text:old.replace(/\$\{[^}]+\}/,field)})
  else update({text:field})
}
</script>
<template>
  <fieldset :disabled="locked" class="cell-form">
    <strong>{{sheet.name}} · {{cell.address}}</strong>
    <label>填入字段
      <select aria-label="填入字段" @change="insert">
        <option value="">选择字段…</option>
        <optgroup v-for="(items,label) in groups" :key="label" :label="label">
          <option v-for="(name,key) in items" :key="key" :value="key">{{name}}</option>
        </optgroup>
      </select>
    </label>
    <label class="content">单元格内容
      <textarea ref="input" rows="2" aria-label="单元格内容" :value="text" maxlength="32767" @input="update({text:$event.target.value})" />
    </label>
    <label>区域设置
      <select aria-label="区域设置" :value="role" @change="setRole($event.target.value)">
        <option v-if="role==='keep'" value="keep">保留原批注</option>
        <option value="none">普通单元格</option>
        <option v-if="cell.address==='A1'" value="area">工作表范围</option>
        <template v-else>
          <option value="equipment">合同明细行</option>
          <option value="postings">往来明细行</option>
          <option value="contracts">底稿原始行</option>
          <option value="ledgers">流水原始行</option>
        </template>
      </select>
    </label>
    <label v-if="role!=='none' && role!=='keep'">结束位置
      <input aria-label="结束位置" :value="end" maxlength="6" @input="update({role,end:$event.target.value.trim().toUpperCase()})">
    </label>
    <div class="trace" v-if="settings">
      <div>
        <p v-for="item in trace" :key="item.name"><b>{{item.name}}</b>　{{item.source}} → {{item.logic}}</p>
        <p v-if="!trace.length">{{text.startsWith('=')?'本表公式，明细展开时合计范围会随行数变化。':'固定内容。选择「填入字段」后，这里会显示源表和计算方法。'}}</p>
      </div>
      <button type="button" @click="settings.openRules()">查看加工规则</button>
    </div>
    <small>选择字段会替换选中文字、已有字段或整格内容。明细行只需在首格设置区域，工作表范围默认自动补齐。</small>
  </fieldset>
</template>
<style scoped>
.cell-form{margin:0;padding:10px 14px;border:none;border-top:1px solid var(--border-default);display:flex;align-items:center;flex-wrap:wrap;gap:8px 12px;min-width:0}
.cell-form label{display:grid;gap:3px;font-size:12px;color:var(--secondary)}
.cell-form strong{color:#1849a0;font-size:13px;overflow-wrap:anywhere}
.content{flex:1;min-width:180px}
.cell-form textarea{border:1px solid var(--border-input);border-radius:5px;padding:4px 8px;resize:vertical;font:12px/1.4 monospace;color:var(--ink);width:100%}
.cell-form input{width:74px}
.cell-form small{width:100%}
.trace{width:100%;display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap;padding:8px 10px;border-radius:6px;background:#eef6f2}
.trace>div{flex:1;min-width:min(260px,100%);overflow-wrap:anywhere}
.cell-form .trace p{color:#234c3b;font-size:13px;line-height:1.6}
.cell-form .trace button{height:30px;color:#116443;font-size:12px}
</style>
