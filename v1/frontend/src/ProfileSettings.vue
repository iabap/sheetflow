<script setup>
import CustomSelect from './CustomSelect.vue'
import {computed,onMounted,provide,ref,shallowRef,watch} from 'vue'
import {api} from './api.js'
import {columnGroups,parseColumns,serializeColumns} from './columns.js'
import {JXLS,appendReplacement} from './templateProtocol.js'
import ProcessingRules from './ProcessingRules.vue'
import TrialSources from './TrialSources.vue'
import WorkbookPreview from './WorkbookPreview.vue'
import TemplateReview from './TemplateReview.vue'
import {useApiActions} from './useApiActions.js'
const props=defineProps({grants:Object}), emit=defineEmits(['unauthorized','dirty']), {busy,error,run}=useApiActions(emit)
const revision=ref(0)
const defaults={sumInvoices:false,keepLedgerRows:false,disableTextMatch:false,warnBalance:false,blockUnmatched:false,allOrNothing:false}
const cutoff=ref('2026-10-31'),result=shallowRef(null)
const steps=[{id:2,title:'两份源表'},{id:1,title:'加工规则'},{id:0,title:'模板与主体'},{id:3,title:'试算预览'}]
const hasTemplate=computed(()=>profile.value?.templateAvailable && profile.value.templateMode===JXLS)
function switchSubject(code){const p=rows.value.find(r=>r.subjectCode===code);if(p&&mayLeave())run('open',()=>open(p.id))}
function switchVersion(id){const p=versions.value.find(r=>r.id===id);if(p&&mayLeave())init(p)}
const rows=ref([]), versions=ref([]), profile=ref(null), tab=ref(0), fields=ref({}), rules=ref({}), columns=ref({}), samples=ref({}), tags=ref([]), entry=ref(''), anchor=ref({}), notice=ref(''), base=ref(''), code=ref(''), name=ref(''), stale=ref(false)
const current=computed(()=>profile.value?.id===versions.value[0]?.id), creating=computed(()=>props.grants.publishers.filter(c=>!rows.value.some(r=>r.subjectCode===c)))
const snapshot=computed(()=>JSON.stringify([fields.value,rules.value,columns.value,tags.value])), dirty=computed(()=>!!profile.value&&(base.value!==snapshot.value||!!anchor.value.file||!!anchor.value.pending||!!entry.value));watch(dirty,x=>emit('dirty',x))
function mayLeave(){return !dirty.value||confirm('未发布的设置将被放弃，继续吗？')}
function init(p){revision.value++;profile.value=p;fields.value={subjectName:p.subjectName,title:p.title,address:p.address,contact:p.contact};rules.value={...defaults,...JSON.parse(p.rules||'{}')};columns.value=parseColumns(p.columns);tags.value=p.accounts.split(',');entry.value='';anchor.value={};samples.value={};base.value=snapshot.value}
async function open(id){versions.value=await api.versions(id);init(versions.value[0]);stale.value=false}
async function refresh(preferred){rows.value=(await api.profiles()).filter(p=>props.grants.publishers.includes(p.subjectCode));const p=rows.value.find(p=>p.subjectCode===preferred)||rows.value[0];if(p)await open(p.id);code.value=creating.value[0]||''}
onMounted(()=>run('list',()=>refresh()))
function addTags(){const a=entry.value.trim().split(/[,，;；\s]+/).filter(Boolean);if(a.some(s=>!/^[-\w]{1,24}$/.test(s)))throw Error('科目须为 1–24 位编码');tags.value=[...new Set([...tags.value,...a])];entry.value=''}
provide('processing',{rules,columns,openRules:()=>tab.value=1})
const kinds=['ar','ledger']
const picked=computed(()=>kinds.filter(kind=>samples.value[kind]))
function sample(kind,file){
  if(!file||!current.value)return
  return run('sample',async()=>{
    delete samples.value[kind]
    const res=await api.inspect(profile.value.id,kind,file,true)
    samples.value[kind]={...res,file}
    Object.assign(columns.value,res.matched)
  })
}
watch([snapshot,revision,cutoff,entry,()=>anchor.value.file,()=>anchor.value.pending,
       ...kinds.map(kind=>()=>samples.value[kind]?.file)],()=>result.value=null)
function trial(){
  return run('trial',async()=>{
    addTags()
    if(!tags.value.length)throw Error('请在加工规则中加入总账科目')
    const body=new FormData()
    body.set('profileId',profile.value.id)
    body.set('subjectName',fields.value.subjectName)
    body.set('cutoff',cutoff.value)
    body.set('columns',serializeColumns(columns.value))
    body.set('rules',JSON.stringify(rules.value))
    body.set('accounts',tags.value.join(','))
    if(anchor.value.file)body.set('template',anchor.value.file)
    else if(hasTemplate.value)body.set('published','true')
    for(const kind of picked.value)body.set(kind,samples.value[kind].file)
    result.value=null
    result.value=await api.trial(body)
  })
}
function publish(){return run('publish',async()=>{if(!current.value||stale.value||anchor.value.busy||anchor.value.pending||(anchor.value.file&&!anchor.value.valid))return;addTags();if(!fields.value.subjectName.trim()||!tags.value.length)throw Error('主体名称和总账科目不能为空');let b=new FormData();Object.entries(fields.value).forEach(([k,v])=>b.append(k,v));b.append('rules',JSON.stringify(rules.value));b.append('accounts',tags.value.join(','));b.append('columns',serializeColumns(columns.value));await appendReplacement(b,anchor.value,hasTemplate.value,()=>api.standardFile(profile.value.id));const result=await api.publish(profile.value.id,b);stale.value=true;notice.value=`已发布 v${result.version}。`;await refresh(result.subjectCode)})}
</script>
<template><section class="panel"><header class="section-head"><div><h1>方案与主体设置</h1><p>先核对底稿和明细账的列名，再设置加工规则、标注模板。可先用内置示例试算，发布后仅对新批次生效。</p></div><div class="subject-actions" :inert="!!busy||anchor.busy"><details v-if="creating.length"><summary class="control">新建主体</summary><CustomSelect label="新建主体编码" v-model="code" :options="creating.map(value=>({value,label:value}))"/> <input v-model="name" maxlength="100" placeholder="合成主体名称"> <button @click="mayLeave()&&run('create',async()=>{await api.addSubject(code,name);notice='已创建主体';await refresh(code)})">创建主体</button></details><el-button v-if="profile" type="primary" :disabled="!current||!!busy||anchor.busy||anchor.pending||(anchor.file&&!anchor.valid)||stale" @click="publish">发布新版本</el-button></div></header><p v-if="error" role="alert" class="inline-error">{{error}}</p><p role="status">{{notice}}</p>
<template v-if="profile"><div class="context settings-context"><span>发函主体</span><CustomSelect label="发函主体" :model-value="profile.subjectCode" :disabled="!!busy||anchor.busy" :options="rows.map(p=>({value:p.subjectCode,label:p.subjectCode+' · '+p.subjectName+' · '+(p.active?'启用':'停用')}))" @update:model-value="switchSubject"/></div><p v-if="!current">当前查看历史版本，不可编辑。</p>
<div class="settings-nav"><nav class="tabbar" aria-label="方案设置步骤">
  <button v-for="(step,i) in steps" :key="step.id" :aria-pressed="tab===step.id" :disabled="!!busy||anchor.busy" @click="tab=step.id">
    <span aria-hidden="true">{{i+1}}</span>{{step.title}}
  </button>
</nav><div class="version-picker"><span>查看方案版本</span><CustomSelect label="查看方案版本" :model-value="profile.id" :disabled="!!busy||anchor.busy" :options="versions.map(p=>({value:p.id,label:'v'+p.version}))" @update:model-value="switchVersion"/><span class="badge">{{current?'当前生效':'历史版本'}}</span></div></div>
<div :inert="!current||!!busy||stale"><div v-show="tab===0">
  <div class="field-grid"><label>主体名称 <input v-model="fields.subjectName" maxlength="100"></label>
    <p class="hint">模板决定填在哪里。点「在线标注」查看每格怎么算，或到<button type="button" class="jump" aria-label="调整加工规则" @click="tab=1">加工规则</button>调整合并、匹配和流水列示方式。</p>
  </div>
  <TemplateReview :key="revision" :profile-id="profile.id" :published="hasTemplate"
    :locked="!current||!!busy||stale" :historical="!current"
    @state="anchor=$event" @unauthorized="emit('unauthorized',$event)"/>
</div>
<ProcessingRules v-show="tab===1" :rules="rules" :columns="columns" @trial="tab=3">
  <template #accounts>
    <div class="accounts">
      <strong>纳入总账科目</strong>
      <button class="account-tag" v-for="c in tags" :key="c" :aria-label="`移除科目 ${c}`" @click="tags=tags.filter(t=>t!==c)">{{c}} ×</button>
      <input v-model="entry" aria-label="加入总账科目" placeholder="输入科目，多个用逗号分隔" @keydown.enter.prevent="run('tags',addTags)">
      <button @click="run('tags',addTags)">加入</button>
    </div>
  </template>
</ProcessingRules>
<div v-show="tab===2">
  <div class="source-intro">
    <p>各选一份 .xlsx 样本，核对系统字段对应的表头。可手动输入列名，留空按默认表头识别。<br>这里只保存列名，样本用于本次试算。新建批次时再上传当期两份文件。</p>
    <button @click="tab=1">下一步，设置加工规则</button>
  </div>
  <div class="mapping-grid">
    <div class="map-sample" v-for="(group,i) in columnGroups" :key="group.name"
        @dragover.prevent @drop.prevent="sample(kinds[i],$event.dataTransfer.files[0])">
      <h3>{{group.name}}</h3>
      <p>{{i?'用客户编码和付款参考找到合同，生成往来明细。':'按询证函编号分函，生成询证函和设备报表。'}}</p>
      <label class="sample-drop">{{samples[kinds[i]]?.file.name||'选择或拖入合成样本'}}
        <input class="sr-file" type="file" accept=".xlsx" aria-label="选择或拖入合成样本"
          @change="sample(kinds[i],$event.target.files[0]);$event.target.value=''">
      </label>
      <div class="sample-actions">
        <button class="jump" @click="run('download',()=>api.sample('trial-'+kinds[i]))">下载{{i?'明细账':'底稿'}}示例</button>
        <template v-if="samples[kinds[i]]">
          <small>{{samples[kinds[i]].sheet}} · 表头在第 {{samples[kinds[i]].headerRow}} 行</small>
          <button class="jump" @click="delete samples[kinds[i]]">移除样本</button>
        </template>
      </div>
      <div v-for="[key,label,aliases] in group.fields" :key="key" class="field">
        <label :for="key">{{label}} {{['ar.invoiced','ar.shipDate','ar.model','ar.zone','ledger.type','ledger.voucher','ledger.reversal','ledger.contract','ledger.text'].includes(key)?'（选填）':'*'}}</label>
        <el-select :id="key" v-model="columns[key]" :disabled="!current||!!busy||stale" clearable filterable allow-create default-first-option :placeholder="aliases">
          <el-option v-for="h in [...new Set(samples[kinds[i]]?.headers||[])]" :key="h" :value="h" :label="h"/>
        </el-select>
        <small v-if="samples[kinds[i]]">{{samples[kinds[i]].examples[columns[key]]?.join(' · ')}}</small>
      </div>
    </div>
  </div>
</div>
<section v-show="tab===3" class="trial">
  <h2>用两份源表试算</h2>
  <p>使用{{anchor.file?'待发布模板':hasTemplate?'当前模板':'标准模板'}}和本次设置，预览第一封可生成的函。不创建批次，不发布版本。</p>
  <div class="trial-files">
    <div v-for="(kind,i) in kinds" :key="kind"><strong>{{columnGroups[i].name}}</strong>
      <p>{{samples[kind]?.file.name || (picked.length?'未选择':'内置示例')}}</p>
    </div>
    <button @click="tab=2">选择两份源表</button>
  </div>
  <p v-if="picked.length===0">内置示例使用标准表头。同一合同有两行底稿，开票各 80 元。试算后看「设备报表」F8，再切换开票规则试算。自定义表头请用自己的两份样本验证。</p>
  <p v-if="picked.length===1" class="bad">请补齐另一份样本，或移除当前样本后使用内置示例。</p>
  <p v-if="anchor.pending || (anchor.file&&!anchor.valid)" class="bad">请先在「模板与主体」应用标注并通过校验。</p>
  <div class="toolbar">
    <label>截止日期 <input type="date" v-model="cutoff"></label>
    <button class="primary" @click="trial" :disabled="!!busy||!cutoff||picked.length===1||anchor.busy||anchor.pending||(anchor.file&&!anchor.valid)">
      {{busy==='trial'?'正在试算…':picked.length?'用样本试算':'用内置示例试算'}}
    </button>
  </div>
  <template v-if="result">
    <p role="status">共 {{result.groups}} 封，阻断 {{result.blocked}} 封。{{result.batchBlocked?'已开启整批校验，存在阻断时无法生成。':!result.book?'没有可生成的函件。':''}}</p>
    <details v-if="result.issueCount" open>
      <summary>校验提示 {{result.issueCount}} 条（最多显示 10 条）</summary>
      <p v-for="(issue,i) in result.issues" :key="i">{{issue.source==='ar'?'底稿':'明细账'}} · {{issue.sheet}} 第 {{issue.row}} 行　{{issue.message}}</p>
    </details>
    <template v-if="result.book">
      <h3>{{result.group}} · {{result.customer}}</h3>
      <p>底稿 {{result.arRows}} 行，函面余额 {{result.balance}} 元。匹配流水 {{result.ledgerRows}} 笔，净额 {{result.net}} 元。</p>
      <TrialSources :result="result"/>
      <WorkbookPreview :result="result.book"/>
    </template>
  </template>
</section>
</div>
<button v-if="stale" @click="run('refresh',()=>refresh(profile.subjectCode))">刷新已发布版本</button>
</template></section></template>

<style scoped>
.tabbar span{font-size:12px;margin-right:6px}
.hint,.source-intro p,.trial p{color:var(--secondary);font-size:13px;line-height:1.7;align-self:end;overflow-wrap:anywhere}
.panel button.jump{border:0;color:var(--primary);padding:0 3px;background:none;height:auto;font-size:inherit}
.accounts,.source-intro,.sample-actions,.trial-files{display:flex;align-items:center;flex-wrap:wrap;gap:6px 12px}
.accounts,.sample-actions,.sample-drop,.trial p{margin:8px 0}
.source-intro,.sample-actions{justify-content:space-between}
.sample-actions{font-size:13px}
.map-sample,.trial-files>div{min-width:0;overflow-wrap:anywhere}
.trial-files{background:var(--bg-subtle);border-radius:8px;padding:14px 16px;margin:14px 0}
.trial-files>div{flex:1;min-width:min(200px,100%)}
.trial-files p{margin:2px 0 0}
.trial .bad{color:#b45309}
</style>
