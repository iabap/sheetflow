<script setup>
import SerialPicker from './SerialPicker.vue'
import {computed,ref} from 'vue'
const props=defineProps({plan:Object,rules:Array,fields:Object,result:Object,layout:Boolean,busy:Boolean,configure:Boolean})
const emit=defineEmits(['preview','trial','single'])
const split=computed(()=>props.plan.split)
const files=computed(()=>props.result?.files||[])
const group=computed(()=>files.value[props.result?.index])
const sources=computed(()=>[...new Set((props.layout?props.plan.bindings:props.plan.outputs).map(b=>b.input).filter(v=>v&&v!==split.value.input))])
const available=computed(()=>[...props.plan.sources,...props.plan.steps].map(s=>s.name))
const all=ref(false)
function changeInput(){
  const s=split.value
  if(!props.fields[s.input]?.includes(s.field))s.field=''
  s.keys={}
}
function setField(input,value){
  const s=split.value
  const map=new Map(Object.entries(s.keys||{}))
  if(value)map.set(input,value)
  else map.delete(input)
  s.keys=Object.fromEntries(map)
}
function token(event){
  if(event.target.value)split.value.pattern=(split.value.pattern||'')+event.target.value
  event.target.value=''
}
</script>
<template>
<section class="delivery-editor" :class="{configure}" :inert="busy">
  <template v-if="configure"><header>
    <b>分别生成 Excel，打包下载</b>
    <button class="link" @click="emit('single')">改为单一工作簿</button>
  </header>
  <SerialPicker :config="split" :rules="rules" split/>
  <div class="setup">
    <label>按哪张表生成<select v-model="split.input" aria-label="拆分主表" @change="changeInput">
      <option v-for="name in available" :key="name">{{name}}</option>
    </select></label>
    <label>按哪一列区分文件<select v-model="split.field" aria-label="拆分字段" @change="split.keys={}">
      <option value="">选择字段</option><option v-for="f in fields[split.input]" :key="f">{{f}}</option>
    </select></label>
    <label>文件名规则<input v-model="split.pattern" aria-label="文件名规则" maxlength="160" placeholder="{序号}_{分组}"></label>
    <select aria-label="插入命名字段" value="" @change="token">
      <option value="">＋ 插入字段</option>
      <option v-if="split.serialRule" value="{流水号}">流水号</option><option value="{序号}">三位序号</option><option value="{分组}">分组值</option>
      <option value="{分组:02}">分组值 · 补足两位</option><option value="{序号:02}">序号 · 补足两位</option>
      <option v-for="f in fields[split.input]" :key="f" :value="'{'+f+'}'">{{f}}</option>
    </select>
    <button class="primary" :disabled="!split.field" @click="emit('trial')">预览文件清单</button>
  </div>
  <small>例如选择客户编号，两个客户会得到两份 Excel，分别只包含各自的数据。用 {分组:02} 将原编号 7 补为 07，用 {序号:02} 重新编号。文件名可用组内唯一的值，自动添加 .xlsx，重名加编号。每批最多 2000 份。</small>
  <div v-if="sources.length" class="pairs">
    <b>其他表的对应字段</b>
    <label v-for="src in sources" :key="src">{{src}}
      <select :aria-label="src+' 的对应字段'" :value="split.keys?.[src]||''" @change="setField(src,$event.target.value)">
        <option value="">{{fields[src]?.includes(split.field)?'同名 · '+split.field:'请选择字段'}}</option>
        <option v-for="f in fields[src]" :key="f" :value="f">{{f}}</option>
      </select>
    </label>
  </div>
  </template>
  <template v-if="group">
    <div class="preview">
      <b>{{/客户|SAP代码/.test(split.field)?'每位客户一份':'按「'+split.field+'」分别生成'}} · 共 {{files.length}} 份文件</b>
      <label>预览文件
        <select aria-label="预览文件" :value="result.index" @change="emit('preview',Number($event.target.value))">
          <option v-for="(file,i) in files" :key="file.name" :value="i">{{file.name}}</option>
        </select>
      </label>
      <span v-show="configure" v-for="(n,name) in group.counts" :key="name">{{name}} {{n}} 行</span>
      <button class="link" @click="all=!all">{{all?'收起清单':'查看全部文件'}}</button>
    </div>
    <div class="manifest" v-if="all">
      <button v-for="(file,i) in files" :key="file.name" :aria-pressed="i===result.index" @click="emit('preview',i)">
        <span>{{file.key}}</span><b>{{file.name}}</b>
        <small>{{Object.entries(file.counts).map(([key,n])=>key+' '+n+' 行').join(' · ')}}</small>
      </button>
    </div>
  </template>
</section>
</template>
<style scoped>
.delivery-editor{border-top:1px solid #e4ebe7;background:#f6faf8;padding:7px 18px;overflow-wrap:anywhere;font-size:12px;color:var(--secondary)}
.delivery-editor:empty{display:none}
.delivery-editor.configure{padding-block:14px}
header,.pairs,.preview{display:flex;gap:8px 14px;align-items:center;flex-wrap:wrap}
header{justify-content:space-between;font-size:13px;color:var(--ink)}
.setup{display:grid;gap:10px;grid-template-columns:minmax(120px,1fr) minmax(140px,1fr) minmax(160px,2fr) 155px auto;align-items:end;margin:10px 0 6px}
.setup label{display:grid;gap:4px;min-width:0;font-weight:550}
.delivery-editor :is(input,select,button.primary){min-width:0;height:32px;font-size:13px}
.delivery-editor :is(input,select){color:var(--ink);font-weight:400;background-color:white}
.setup input,.setup select{width:100%}
.pairs{background:white;border:var(--edge);border-radius:8px;margin-top:12px;padding:10px 12px}
.pairs b{color:var(--ink)}
.pairs label,.preview label{max-width:100%;display:flex;gap:6px;align-items:center;white-space:nowrap}
.pairs label{white-space:normal;flex-wrap:wrap}
.pairs select,.preview select{max-width:min(100%,340px)}
.preview select{height:30px}
.configure .preview{margin-top:12px;padding-top:12px;border-top:var(--edge)}
.preview b{padding:3px 10px;background:var(--soft);border-radius:99px;color:var(--green);font-weight:600}
.manifest{overflow:auto;max-height:230px;margin-top:10px;border:var(--edge);border-radius:8px;background:white}
.manifest button{
  display:grid;grid-template-columns:minmax(0,1fr) minmax(0,3fr) minmax(0,3fr);align-items:center;gap:10px;
  width:100%;border:0;border-radius:0;height:auto;text-align:left;padding:8px 12px;
  overflow-wrap:anywhere;white-space:normal;color:var(--ink)
}
.manifest button+button{border-top:var(--edge)}
.manifest button[aria-pressed=true]{background:var(--soft);box-shadow:inset 3px 0 var(--green)}
.manifest span,.manifest small{background:#f0f4f2;color:var(--secondary);padding:2px 8px;font-size:11px;max-width:100%}
.manifest span{border-radius:5px;font-family:ui-monospace,monospace;justify-self:start}
.manifest small{border-radius:12px;text-align:right;justify-self:end}
.manifest button[aria-pressed=true] :is(span,small){background:white;color:var(--green)}
@media(max-width:720px){
  .delivery-editor:not(.configure) .preview{gap:4px 8px}
  .delivery-editor:not(.configure) .preview b{padding:0;background:none}
  .delivery-editor:not(.configure) .preview label{order:3;width:100%}
  .delivery-editor:not(.configure) .preview button{margin-left:auto}
  .delivery-editor:not(.configure) .preview select{flex:1}
}
@media(max-width:940px){
  .setup{grid-template-columns:repeat(2,minmax(0,1fr))}
  .setup label:nth-child(3){grid-column:span 2}
  .delivery-editor{padding-inline:12px}
  .setup button{font-size:12px}
  .manifest button{grid-template-columns:minmax(0,1fr) minmax(0,3fr);gap:6px}
  .manifest small{grid-column:span 2}
}
</style>
