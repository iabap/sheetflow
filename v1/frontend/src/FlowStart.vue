<script setup>
import MaskingRules from './MaskingRules.vue'
import {referenceProblem} from './agentWorkspace.js'
import {requirementHint} from './designConversation.js'
import {draftSummaryText,formatDraftTime} from './flowDrafts.js'
import {author} from './platform.js'
import {computed,onBeforeUnmount,inject,nextTick,ref,watch} from 'vue'
import {api} from './api.js'
import {examples,blank,masterGoal,clone} from './flow.js'
import {sourceQueue} from './sourceQueue.js'
import {arrange,hasSameStructure,importPlan} from './flowImport.js'
import WorkbookPreview from './WorkbookPreview.vue'
const referenceFile=ref(null),layoutReading=ref(false),staging=ref(false)
const layoutProblem=ref(''),referenceError=ref(''),dragTarget=ref('')
const attachmentLocked=computed(()=>!!props.busy||staging.value)
function dropAttachment(event,isLayout){
  dragTarget.value=''
  if(attachmentLocked.value||(isLayout&&layoutReading.value))return
  const files=event.dataTransfer.files
  if(files.length!==1){
    const error=isLayout?layoutProblem:referenceError
    error.value='请一次拖入一个文件'
    return
  }
  if(isLayout)pickLayout(files[0])
  else pickReference(files[0])
}
function pickReference(file){
  if(attachmentLocked.value)return
  referenceError.value=referenceProblem(file)
  if(file&&!referenceError.value)referenceFile.value=file
}
const handoff=inject('flowHandoff')
const props=defineProps({code:String,saved:Array,drafts:Array,busy:String})
const emit=defineEmits(['begin','open','dirty','unauthorized','resume','delete-draft'])
const queue=sourceQueue((file,progress)=>api.inspectSource(props.code,file,undefined,undefined,progress),
  message=>emit('unauthorized',message))
const {rows,jobs,pending,visible}=queue
onBeforeUnmount(queue.stop)
const goal=ref(''),layout=ref(null),reading=ref(false),problem=ref(''),over=ref(false)
const sample=ref(false),reuse=ref(false)
const preview=ref(null),previewDialog=ref(null)
async function showPreview(item){
  preview.value=item
  await nextTick()
  previewDialog.value.showModal()
}
const caseGoal=masterGoal
const revisionGoal='把「计算未开票」这一步改为 Excel 公式，未开票金额等于合同金额减已开票金额并四舍五入到两位小数。沿用现有步骤名、列名、模板标注和每位客户一份的规则。'
function setReuse(value){
  reuse.value=value
  if([caseGoal,revisionGoal].includes(goal.value))goal.value=value?revisionGoal:caseGoal
}
function resetSample(){
  if(sample.value&&[caseGoal,revisionGoal].includes(goal.value))goal.value=''
  reuse.value=false
  sample.value=false
}
const selected=computed(()=>rows.value.filter(r=>r.enabled))
const canMerge=computed(()=>hasSameStructure(rows.value))
const dirty=computed(()=>!!(jobs.value.length||goal.value.trim()||layout.value||referenceFile.value||layoutReading.value||reading.value))
const locked=computed(()=>!!props.busy||reading.value||pending.value||layoutReading.value)
const {master,...otherExamples}=examples
watch(dirty,v=>emit('dirty',v))
function fail(e,target=problem){
  if(e.status===401)emit('unauthorized',e.message)
  target.value=e.message
}
function read(files){
  over.value=false
  if(!files.length||attachmentLocked.value||reading.value)return
  resetSample()
  problem.value=queue.add(files)
}
async function changeHeader(row,value){
  resetSample()
  reading.value=true;problem.value=''
  try{
    const [hint]=await api.inspectSource(props.code,row.file,row.index,Number(value))
    Object.assign(row,hint)
    row.enabled=!row.warning&&!row.hidden
  }catch(e){fail(e)}
  finally{reading.value=false}
}
async function pickLayout(file){
  if(!file||attachmentLocked.value||layoutReading.value)return
  layoutReading.value=true;layoutProblem.value=''
  try{
    if(!/[.]xlsx$/i.test(file.name)||!file.size||file.size>5242880)throw Error('请选择不超过 5 MB 的 .xlsx 版式')
    resetSample()
    layout.value={file,...await api.inspectLayout(props.code,file)}
  }catch(e){fail(e,layoutProblem)}
  finally{layoutReading.value=false}
}
async function stageMaster(){
  if(dirty.value&&!confirm('用案例文件替换本页已选资料和要求？'))return
  staging.value=true;reading.value=true
  try{
    const files=await Promise.all(master.files.flat().map(([key,label])=>api.flowExample(props.code,key,label)))
    const file=await api.flowExample(props.code,'master','master')
    const inspected=await api.inspectLayout(props.code,file)
    referenceError.value=layoutProblem.value=''
    jobs.value=[];layout.value={file,...inspected};goal.value='';referenceFile.value=null
    reading.value=false
    problem.value=queue.add(files)
    await queue.idle()
    sample.value=rows.value.length===files.length&&!problem.value
  }catch(e){fail(e)}
  finally{reading.value=false;staging.value=false}
}
function begin(ai){
  try{
    problem.value=''
    const inputs=rows.value.length?importPlan(rows.value):{plan:blank(),groups:[[]]}
    if(reuse.value)inputs.plan={...clone(master.plan),sources:inputs.plan.sources}
    emit('begin',{...inputs,referenceFile:referenceFile.value,layout:layout.value,goal:goal.value.trim(),ai,reference:reuse.value,sampleTitle:sample.value?master.title:''})
  }catch(e){fail(e)}
}
</script>

<template>
<div class="start" :inert="!!busy">
  <section class="intake">
    <h1>合并、整理和生成 Excel 报表</h1>
    <p>上传数据，描述处理要求。核对助手建议的规则后，即可预览和导出。</p>
    <fieldset :disabled="attachmentLocked||reading">
      <label class="dropzone" :class="{over,compact:jobs.length}" @dragover.prevent="over=true" @dragleave="over=false" @drop.prevent="read([...$event.dataTransfer.files])">
        <input class="sr-file" type="file" multiple accept=".xlsx,.xls,.csv" aria-label="批量导入数据文件" @change="read([...$event.target.files]);$event.target.value=''">
        <svg v-if="!jobs.length" width="166" height="78" viewBox="0 0 166 78" fill="none" aria-hidden="true">
          <g stroke="#91baa9" stroke-width="1.4"><path d="M45 20h17q8 0 8 9v20q0 9-8 9H45M70 39h34m-6-6 6 6-6 6"/>
          <g fill="white"><rect x="9" y="4" width="38" height="30" rx="5"/><rect x="9" y="44" width="38" height="30" rx="5"/></g>
          <path d="M10 14h36M10 24h36M21 14v19M33 14v19M10 54h36M10 64h36M21 54v19M33 54v19"/>
          <circle cx="70" cy="39" r="3" fill="#167052" stroke="none"/></g>
          <rect x="114" y="10" width="43" height="57" rx="5" fill="#e4f4ec" stroke="#318567" stroke-width="1.5"/>
          <path d="M121 21h29M121 29h29M121 37h29M121 45h29M121 53h29M134 22v30" stroke="#83b89e"/>
          <rect x="106" y="27" width="25" height="25" rx="4" fill="#127450"/><path d="m114 34 9 11m-9 0 9-11" stroke="white" stroke-width="2.3"/>
        </svg>
        <b>{{pending?'＋ 继续点击或拖入数据文件':rows.length?'＋ 继续添加数据文件':'拖入数据文件，或点击选择'}}</b>
        <small v-if="!rows.length">最多 64 份 · 每份 ≤ 50 MB · 合计 ≤ 100 MB · 支持 .xlsx / .xls / .csv</small>
      </label>
      <div v-for="job in visible" :key="job.id" class="source-job">
        <span>{{job.file.name}}</span>
        <template v-if="job.state==='failed'">
          <span role="alert" class="bad">{{job.error}}</span>
          <button class="link" @click="queue.retry(job)">重试</button>
          <button class="link" @click="queue.remove(job);problem=''">移除</button>
        </template>
        <small v-else-if="job.state==='queued'">等待上传</small>
        <small v-else-if="job.percent==null">正在识别工作表…</small>
        <template v-else>
          <progress :value="job.percent" max="100" :aria-label="job.file.name"></progress>
          <small>正在上传 {{job.percent}}%</small>
        </template>
      </div>
    </fieldset>
    <fieldset v-if="rows.length" :disabled="locked">
      <div class="mapping" @change="resetSample">
        <header><b>已选 {{selected.length}} / {{rows.length}} 张表</b>
          <template v-if="canMerge">
            <button class="link" title="把表头相同的多份文件合并成一个数据源（上下拼接）" @click="arrange(rows,true);resetSample()">同结构合并</button>
            <button class="link" title="即使表头相同也各自保留为独立数据源（用于分表对比）" @click="arrange(rows,false);resetSample()">各建数据源</button>
          </template>
        </header>
        <small v-if="canMerge">检测到表头相同的多张表：同名将上下合并为一个数据源，不同名则分开处理。</small>
        <div v-for="(r,i) in rows" :key="i" class="entry">
          <label><input type="checkbox" v-model="r.enabled" :aria-label="'使用 '+r.file.name+' '+r.sheet">
            <span>{{r.file.name}}<small>{{r.sheet}}{{r.rowCount>0?' · '+r.rowCount+' 行':''}}{{r.hidden?' · 隐藏表':''}}</small></span></label>
          <label>表头行<input :aria-label="'表头行 '+(i+1)" type="number" min="1" max="100" :value="r.header" @change="changeHeader(r,$event.target.value);$event.target.value=r.header"></label>
          <label>数据源<input v-model="r.name" :aria-label="'数据源 '+(i+1)" maxlength="80"></label>
          <div class="entry-actions">
            <button class="link" :disabled="!!r.warning||!r.preview?.length" @click="showPreview(r)">预览数据</button>
            <button class="link" @click="queue.removeRow(r);problem='';resetSample()">移除</button>
          </div>
          <small v-if="r.warning" class="bad">{{r.warning}}</small>
          <small v-else class="fields"><span v-for="(field,j) in r.fields" :key="j">{{field}}</span></small>
        </div>
      </div>
    </fieldset>
      <div class="attachments" @dragover.prevent @drop.prevent>
        <fieldset class="options" :disabled="attachmentLocked||layoutReading" :class="{dragging:dragTarget==='layout'}"
          @dragover.prevent="!(attachmentLocked||layoutReading)&&(dragTarget='layout')" @dragleave="!$event.currentTarget.contains($event.relatedTarget)&&(dragTarget='')"
          @drop.prevent.stop="dropAttachment($event,true)">
          <div class="layout-info">
            <span class="layout-tag">输出模板</span>
            <template v-if="layout">
              <strong>{{layout.file.name}}</strong>
              <small>{{layout.book.sheets.length}} 张工作表（{{layout.book.sheets.map(s=>s.name).join('、')}}）</small>
            </template>
            <small v-else>可选，默认导出为多工作表文件</small>
          </div>
          <div class="layout-actions">
            <button v-if="layout" class="link" @click="showPreview(layout)">预览版式</button>
            <label class="layout-choice"><input class="sr-file" type="file" accept=".xlsx" aria-label="添加输出模板" @change="pickLayout($event.target.files[0]);$event.target.value=''">
              {{layoutReading?'正在识别模板…':layout?'拖入或更换模板':'拖入或上传 Excel 模板'}}</label>
            <button v-if="layout" class="link" @click="layout=null;layoutProblem='';resetSample()">移除版式</button>
          </div>
          <span v-if="layoutProblem" role="alert" class="bad">{{layoutProblem}}</span>
        </fieldset>
        <fieldset class="options" :disabled="attachmentLocked" :class="{dragging:dragTarget==='reference'}"
          @dragover.prevent="!attachmentLocked&&(dragTarget='reference')" @dragleave="!$event.currentTarget.contains($event.relatedTarget)&&(dragTarget='')"
          @drop.prevent.stop="dropAttachment($event,false)">
          <div class="layout-info">
            <span class="layout-tag">历史成品参考</span>
            <strong v-if="referenceFile">{{referenceFile.name}} · {{Math.ceil(referenceFile.size/1024)}} KB</strong>
            <small>可选，在工作台核对结构和取值规则</small>
          </div>
          <div class="layout-actions">
            <label class="layout-choice"><input class="sr-file" type="file" accept=".xlsx,.zip" aria-label="添加历史成品" @change="pickReference($event.target.files[0]);$event.target.value=''">
              {{referenceFile?'拖入或更换成品':'拖入或上传 .xlsx 或 .zip'}}</label>
            <button v-if="referenceFile" class="link" @click="referenceFile=null;referenceError=''">移除成品</button>
          </div>
          <span v-if="referenceError" role="alert" class="bad">{{referenceError}}</span>
        </fieldset>
      </div>
    <fieldset :disabled="locked">
      <p v-if="layout?.removed.length" class="bad">版式包含 {{layout.removed.length}} 个不支持的公式，导入后请检查被移除的位置。</p>
      <div v-if="sample" class="sample">
        <label><input type="checkbox" :checked="reuse" @change="setReuse($event.target.checked)"> 沿用案例的 9 步加工和 16 处标注</label>
        <p>{{reuse?'已选用案例规则。助手会在这些规则上提出修改。':'只加载了案例文件。留空可让模型根据文件分析，也可以自己填写要求。'}}</p>
        <button v-if="!goal.trim()" class="link" type="button" @click="goal=reuse?revisionGoal:caseGoal">填入案例要求</button>
      </div>
      <label class="goal">
        <span>希望得到什么结果？<small>{{goal.length}} / 1300</small></span>
        <small id="initial-requirements">{{requirementHint}}</small>
        <textarea v-model="goal" aria-label="处理要求" aria-describedby="initial-requirements" rows="6" maxlength="1300" placeholder="例如，订单表和回款表按合同号匹配。只统计已到账的回款，按客户汇总后填入模板的「实收金额」列。"></textarea>
      </label>
      <p v-if="problem" role="alert" class="bad">{{problem}}</p>
      <div class="begin">
        <button :disabled="!selected.length&&(!layout||!!rows.length)" @click="begin(false)">{{layout&&!rows.length?'先查看模板':'手动配置'}}</button>
        <button class="primary" :disabled="!selected.length" @click="begin(true)">{{goal.trim()||layout?'让助手生成方案':'进入工作台'}}</button>
      </div>
      <small>模型可见要求、配置、表头、短标签、结构统计和部分代码值，不发送源表数据行。 <MaskingRules :disabled="!!busy" @unauthorized="emit('unauthorized',$event)"/></small>
    </fieldset>
  </section>
  <dialog v-if="preview" ref="previewDialog" :class="preview.book?'layout-preview':'source-preview'"
    aria-labelledby="preview-title" @close="preview=null">
    <header>
      <div>
        <h2 id="preview-title">{{preview.file.name}}</h2>
        <small v-if="!preview.book">{{preview.sheet}} · 表头第 {{preview.header}} 行 · 共 {{preview.rowCount}} 行{{preview.rowCount>10?'（预览前 10 行）':''}}</small>
      </div>
      <button autofocus @click="previewDialog.close()">关闭</button>
    </header>
    <WorkbookPreview v-if="preview.book" :result="preview.book"/>
    <div v-else class="data-scroll" tabindex="0">
      <table :aria-label="preview.sheet">
        <thead><tr><th>#</th><th v-for="field in preview.fields" :key="field" :title="field">{{field}}</th></tr></thead>
        <tbody>
          <tr v-for="line in preview.preview" :key="line.row">
            <td>第 {{line.row}} 行</td>
            <td v-for="(value,j) in line.values" :key="j" :title="value">{{value}}</td>
          </tr>
        </tbody>
      </table>
    </div>
  </dialog>
  <aside class="library">
    <section v-if="drafts.length" class="drafts">
      <h2>我的草稿</h2>
      <article v-for="d in drafts" :key="d.id">
        <strong>{{d.title||'未命名草稿'}}</strong> <small class="draft-tag">草稿</small>
        <small>{{draftSummaryText(d)}}</small>
        <p v-if="d.description">{{d.description}}</p>
        <footer>
          <small>{{formatDraftTime(d.updatedAt)}}</small>
          <button class="primary" :disabled="locked" @click="emit('resume',d.id)">继续编辑</button>
          <button class="link" :disabled="locked" @click="emit('delete-draft',d.id)">删除</button>
        </footer>
      </article>
    </section>
    <h2>从示例开始</h2>
    <div class="featured">
      <small>真实版式 · 已配置规则</small>
      <button :disabled="locked" @click="emit('open','master')"><strong>{{master.title}}</strong><small>{{master.summary}}</small><span aria-hidden="true">→</span></button>
      <button class="link" :disabled="locked" @click="stageMaster">用这组文件重新生成方案</button>
    </div>
    <button v-for="(ex,key) in otherExamples" :key="key" :disabled="locked" @click="emit('open',key)">
      <strong>{{ex.title}}</strong><small>{{ex.summary}}</small><span aria-hidden="true">→</span>
    </button>
    <header class="saved-heading">
      <h2>我的模板</h2>
      <button class="link" :disabled="locked" @click="emit('open','blank')">＋ 手动创建空白模板</button>
    </header>
    <div v-if="saved.length" class="saved-list">
      <div class="saved-item" v-for="(s,i) in saved" :key="s.id">
        <div>
          <strong>{{s.name}}</strong> <small>v{{s.revision}} · {{s.hasLayout?'自定义版式':'数据工作簿'}}</small>
          <small v-if="s.description">{{s.description}}</small>
          <small v-if="s.changeNote">{{s.changeNote}}</small>
          <small>{{author(s)}}</small>
        </div>
        <button class="primary" :disabled="locked" @click="handoff.toRunner({code,id:s.id})">使用</button>
        <button class="link" :disabled="locked" @click="emit('open',String(i))">编辑</button>
      </div>
    </div>
    <p v-else>保存后的模板会出现在这里。下次替换数据文件，就能沿用加工步骤和版式。</p>
  </aside>
</div>
</template>
<style scoped>
.start{--inset:clamp(22px,3.5vh,40px);display:grid;flex:1;grid-template-columns:minmax(0,1fr) minmax(275px,30%)}
.intake{padding:var(--inset) clamp(24px,5vw,80px);min-width:0}
.intake h1{font-size:clamp(22px,1.85vw,28px);letter-spacing:-.02em;line-height:1.35;font-weight:650}
.intake>p,.library p{margin:7px 0 0;color:var(--secondary);line-height:1.7}
fieldset{padding:0;border:0;margin:18px 0 0;min-width:0}
.dropzone{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:6px;cursor:pointer;min-height:clamp(150px,19vh,208px);border:1.5px dashed #90b9a6;background:#f6fbf8;border-radius:12px;text-align:center;transition:background .16s,border-color .16s,box-shadow .16s}
.dropzone.compact{min-height:55px}
.dropzone:hover,.dropzone.over,.dropzone:focus-within{background:#eef9f3;border-color:var(--green);box-shadow:0 4px 14px rgba(15,107,72,.09)}
.dropzone svg{height:clamp(48px,7vh,78px);margin-bottom:3px;transition:transform .18s}
.dropzone:hover svg,.dropzone.over svg{transform:translateY(-5px)}
.dropzone b{color:var(--green);font-size:15px}
.mapping{margin:18px 0 8px;max-height:375px;overflow:auto;padding-right:4px}
.mapping header,.options,.begin,.entry label{display:flex;align-items:center;gap:8px}
.mapping header{flex-wrap:wrap}
.mapping header b{margin-right:auto}
.mapping>small{display:block;margin:5px 0 10px}
.entry{display:grid;grid-template-columns:minmax(120px,1fr) 106px minmax(132px,.85fr) auto;gap:10px 14px;align-items:center;border:var(--edge);padding:12px;border-radius:9px;background:white;margin:8px 0;box-shadow:0 1px 3px rgba(16,32,25,.035)}
.entry:hover{border-color:var(--accent-border)}
.entry-actions{display:flex;justify-self:end;white-space:nowrap;gap:4px}
.entry .fields{display:flex;gap:5px;flex-wrap:wrap}
.fields span{padding:2px 8px;background:#eef4f1;color:var(--secondary);border-radius:99px;font-size:11px}
.entry label{min-width:0;white-space:nowrap;font-size:12px;color:var(--secondary)}
.entry label span{white-space:normal;overflow-wrap:anywhere;color:var(--ink);font-size:13px;font-weight:550}
.entry label small{display:block;font-weight:400}
.entry>small{grid-column:1/-1;overflow-wrap:anywhere}
.panel .entry label input:not([type=checkbox]){width:100%;min-width:0;height:32px;color:var(--ink)}
.goal{display:grid;grid-template-columns:minmax(0,1fr);gap:6px;font-size:14px;font-weight:600;margin:16px 0}
.goal span{display:flex;align-items:baseline;justify-content:space-between}
.goal small{font-weight:400;color:var(--muted)}
.goal>small{line-height:1.6;color:var(--secondary)}
textarea{min-width:0;min-height:clamp(96px,20vh - 60px,156px);max-height:360px;field-sizing:content;font-weight:400;font-family:inherit;font-size:14px;line-height:1.7;resize:vertical;width:100%;border:1px solid var(--border-input);border-radius:8px;padding:12px 14px}
dialog{margin:auto;width:100%;max-width:min(980px,94vw);max-height:92vh;padding:clamp(12px,2vw,22px);border:0;border-radius:12px;color:var(--ink);box-shadow:0 18px 60px rgba(16,32,25,.2)}
dialog::backdrop{background:#10271c66;backdrop-filter:blur(3px)}
dialog header{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:16px}
dialog header small{display:block;margin-top:4px;overflow-wrap:anywhere}
dialog header button{flex:none}
.source-preview .data-scroll{max-height:64vh;margin:0}
.layout-preview :deep(.viewport){height:min(68vh,620px);max-height:none;min-height:0}
.source-preview table :is(th,td){padding:10px 8px}
.source-preview table th{color:var(--green);background:var(--soft)}
.source-preview td:first-child{font-size:12px;color:var(--secondary)}
.source-job{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin-top:8px;overflow-wrap:anywhere}
.source-job>span:first-child{flex:1;min-width:120px}
.source-job progress{accent-color:var(--green);max-width:40%}
.attachments{margin-top:12px;padding:0 14px;border:var(--edge);border-radius:9px}
.attachments .options{margin:0}
.options.dragging{background:var(--soft);outline:2px dashed var(--green)}
.options .bad{flex-basis:100%}
.options{padding:9px 0;justify-content:space-between;flex-wrap:wrap;gap:6px 12px}
.options+.options{border-top:var(--edge)}
.layout-info,.layout-actions{display:flex;align-items:center;gap:8px;flex-wrap:wrap;min-width:0}
.layout-actions{margin-left:auto}
.layout-info strong{color:var(--ink);font-size:13px;overflow-wrap:anywhere}
.layout-tag{min-width:6em;font-size:13px;font-weight:550;white-space:nowrap}
.layout-choice,.entry label:has(.sr-file){color:var(--green);cursor:pointer;font-weight:550;font-size:12px;padding:4px 6px;border-radius:6px;overflow-wrap:anywhere}
.layout-choice:hover{background:var(--soft)}
.layout-choice:focus-within{outline:2px solid var(--green)}
.begin{justify-content:flex-end;flex-wrap:wrap}
.begin button{padding:0 18px;height:39px}
fieldset>small{display:block;text-align:right;margin-top:10px}
.library{background:#f9fbfa;padding:var(--inset) clamp(18px,2.1vw,34px);border-left:var(--edge);overflow-wrap:anywhere;min-width:0;border-radius:0 0 12px}
.sample{margin-top:12px;padding:12px;background:var(--soft);font-size:13px;line-height:1.7;border-radius:8px}
.drafts{max-height:34vh;overflow:auto;scrollbar-width:thin;margin-bottom:18px}
.drafts article{border-bottom:var(--edge);padding:12px 0;line-height:1.6}
.draft-tag{background:var(--soft);color:var(--green);padding:2px 6px;border-radius:5px}
.drafts article>small+small{display:block;margin-top:4px}
.drafts article p{font-size:13px;display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden}
.drafts footer{margin-top:8px;display:flex;gap:6px;align-items:center;flex-wrap:wrap}
.drafts footer small{margin-right:auto}
.drafts footer button{height:30px}
.library>h2{margin-bottom:12px}
.library button:not(.link,.primary){
  display:grid;grid-template-columns:minmax(0,1fr) auto;gap:4px 10px;width:100%;height:auto;
  text-align:left;white-space:normal;overflow-wrap:anywhere;background:transparent;border-radius:8px;
  border:none;padding:12px 10px;transition:background .16s,transform .16s
}
.library button:not(.link,.primary):hover{background:#ebf3ef}
.library button:hover strong,.library button:hover span{color:var(--green)}
.library button span{grid-area:1/2/3/3;align-self:center;color:#6c8177;font-size:18px;transition:transform .18s}
.library button:hover span{transform:translateX(3px)}
.saved-heading{display:flex;align-items:center;justify-content:space-between;gap:6px;margin:20px 0 8px}
.saved-item{display:flex;align-items:center;gap:6px;border-top:var(--edge);padding:10px 0}
.saved-item div{flex:1;min-width:0}
.saved-item strong+small{white-space:nowrap}
.saved-item small+small{display:block;overflow-wrap:anywhere}
.saved-item button{height:30px;white-space:nowrap}
.featured{padding:15px;margin-bottom:8px;background:white;border:1px solid var(--accent-border);border-radius:10px;box-shadow:0 3px 12px rgba(15,107,72,.05)}
.featured>small{display:inline-block;background:var(--soft);padding:3px 9px;color:var(--green);font-size:11px;font-weight:600;border-radius:99px}
.featured strong{font-size:16px}
.featured button:not(.link){padding:12px 0}
.featured button:not(.link):hover{background:transparent;transform:translateY(-2px)}
.featured button:not(.link) span{color:var(--green)}
.featured button.link{width:100%;height:auto;min-height:32px;margin:0;background:#f6faf8;border:1px solid #daebe1;font-size:12px}
.featured button.link:hover{background:var(--soft);border-color:var(--accent-border)}
.bad{color:#a33918;overflow-wrap:anywhere}
@media(min-width:761px){
  .library{display:flex;flex-direction:column}
  .saved-list{flex:1 1 0px;min-height:150px;overflow:auto;scrollbar-width:thin}
}
@media(max-width:1030px){
  .entry{grid-template-columns:minmax(0,1fr) 124px}
  .entry label:nth-child(3){grid-column:1}
  .intake{padding-inline:24px}
}
@media(max-width:900px){
  .layout-info{display:grid;gap:3px}
}
@media(max-height:800px) and (min-width:761px){
  .start{--inset:18px}
  fieldset{margin-top:12px}
  .dropzone:not(.compact){min-height:132px}
  .options{padding-block:6px}
  .goal{margin:12px 0}
  .library button:not(.link,.primary){padding-block:8px}
  .saved-heading{margin-top:12px}
}
@media(max-width:760px){
  .start{grid-template-columns:minmax(0,1fr)}
  .library{border:0;border-top:var(--edge);border-radius:0 0 12px 12px}
  .intake{padding:22px 16px}
  .intake h1{font-size:clamp(20px,6vw,22px)}
  .dropzone{padding:10px}
  .options:not(:has(button)){flex-wrap:nowrap}
  .options:not(:has(button)) .layout-actions{flex:none}
  fieldset>small{text-align:left}
  .entry{grid-template-columns:minmax(0,1fr) 105px;gap:8px}
  .begin button{padding:0 9px}
}
</style>
