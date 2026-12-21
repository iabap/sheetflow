<script setup>
import FlowTransfer from './FlowTransfer.vue'
import {trialMemo} from './flowUploads.js'
const previewOnce=trialMemo()
import MaskingRules from './MaskingRules.vue'
import {emptyOverrides,excludeGroups,mergeFixes,runtimeRules,evidenceSummary} from './flow.js'
import TemplateDiff from './TemplateDiff.vue'
import FlowJob from './FlowJob.vue'
import {useFlowJob} from './flowJobs.js'
import {sourceProblem} from './flowImport.js'
import {author,timestamp,visibilityLabels,grantMembers,roles} from './platform.js'
import {computed,inject,nextTick,onMounted,ref,shallowRef,watch} from 'vue'
import {api} from './api.js'
import {useApiActions} from './useApiActions.js'
import FlowIcon from './FlowIcon.vue'
import WorkbookPreview from './WorkbookPreview.vue'

const props=defineProps({grants:Object})
const emit=defineEmits(['unauthorized','dirty'])
const handoff=inject('flowHandoff')
const {busy,error,run}=useApiActions(emit)
const {job,exporting,submit,cancel}=useFlowJob(emit,error)
const codes=ref([]),code=ref(''),templates=shallowRef([]),selected=shallowRef(null)
const groups=ref([]),over=ref(-1),result=shallowRef(null),preview=ref(null)
const alert=ref(null),diagnosis=shallowRef(null),report=ref(null),collapsed=ref(false),trialFailed=ref(false)
const query=ref(''),category=ref('全部')
const filters={
  全部:()=>true,指定成员:t=>t.visibility==='RESTRICTED',团队共享:t=>t.visibility==='SHARED',仅自己:t=>t.visibility==='PRIVATE',
  自定义版式:t=>t.hasLayout,批量打包:t=>t.split,已归档:t=>t.archived
}
const cards=computed(()=>{
  const keyword=query.value.trim().toLowerCase()
  return Array.from(directory.value.values(),versions=>versions[0]).filter(t=>
    !!t.archived===(category.value==='已归档')&&filters[category.value](t)&&[t.name,t.description,t.changeNote,t.createdByName,t.createdBy]
      .some(text=>text?.toLowerCase().includes(keyword)))
})
const capabilities=t=>[t.stepCount+' 步加工',t.hasLayout?'自定义版式':t.outputCount+' 张表',t.split?'批量打包':'单一工作簿']
const overview=computed(()=>diagnosis.value?.overview)
const verdict=computed(()=>{
  const {status,issues}=diagnosis.value
  return status==='PASS'?'体检通过':'发现 '+issues.length+' 项'+(status==='WARN'?'提醒':'异常')
})
const compareModal=ref(),editModal=ref(),draft=ref(null),action=ref(''),notice=ref('')
const grantModal=ref(),permissions=ref(),members=ref([])
function openPermissions(){
  run('grants',async()=>{
    permissions.value=await api.flowGrants(code.value,selected.value.id)
    members.value=grantMembers(permissions.value)
    grantModal.value.showModal()
  })
}
function savePermissions(){
  run('permissions',async()=>{
    const grants=members.value.filter(m=>m.selected).map(({username,permission})=>({username,permission}))
    const visibility=permissions.value.visibility
    await api.saveFlowGrants(code.value,selected.value.id,{visibility,grants})
    templates.value=templates.value.map(t=>t.name===selected.value.name?{...t,visibility}:t)
    selected.value={...selected.value,visibility}
    grantModal.value.close()
    notice.value='已更新模板权限'
  })
}
function filterMarket(label){
  notice.value=''
  if(label!=='已归档'){category.value=label;return}
  run('archiveList',async()=>{
    templates.value=await api.runnableFlows(code.value,true)
    category.value=label
  })
}
function compare(target,base){
  run('compare',async()=>compareModal.value.open(target.name,await api.diffFlow(code.value,target.id,base.id)))
}
async function reloadMarket(id){
  templates.value=await api.runnableFlows(code.value,category.value==='已归档')
  select(templates.value.find(t=>t.id===id)||null)
}
function archive(t){
  if(!t.archived&&!confirm('确认归档「'+t.name+'」的全部版本？恢复后才能继续运行。'))return
  run('archive',async()=>{
    await api.archiveFlow(code.value,t.id,!t.archived)
    category.value='全部'
    await reloadMarket()
    notice.value='已'+(t.archived?'恢复':'归档')+'「'+t.name+'」'
  })
}
function remove(t){
  if(!confirm('确认永久删除「'+t.name+'」的全部版本？删除后无法恢复。'))return
  run('delete',async()=>{
    await api.deleteFlow(code.value,t.id)
    await reloadMarket()
    notice.value='已删除「'+t.name+'」'
  })
}
function edit(t,kind){
  action.value=kind
  draft.value={id:t.id,revision:t.revision,name:t.name.slice(0,75)+' 副本',visibility:t.visibility,description:t.description,changeNote:''}
  error.value=''
  editModal.value.showModal()
}
function dismiss(){
  if(draft.value){draft.value=null;error.value=''}
}
function commit(){
  run(action.value,async()=>{
    const {id,name,visibility,description,changeNote}=draft.value
    const result=action.value==='clone'?await api.cloneFlow(code.value,id,{name,visibility,description})
      :await api.rollbackFlow(code.value,id,changeNote)
    draft.value=null
    editModal.value.close()
    category.value='全部'
    query.value=''
    await reloadMarket(result.id)
    notice.value='已创建「'+result.name+'」v'+result.revision
  })
}
function showMarket(){
  if(busy.value)return false
  select(null)
}
defineExpose({showHome:showMarket})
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
const overrides=ref(emptyOverrides()),chosen=ref([])
const ruleSummary=computed(()=>runtimeRules(overrides.value))
function invalidate(){
  overrides.value=emptyOverrides()
  chosen.value=[]
  if(!exporting.value)job.value=null
  result.value=diagnosis.value=null
  trialFailed.value=false
  error.value=''
  over.value=-1
}
function select(template){
  notice.value=''
  selected.value=template
  groups.value=template?.sources.map(()=>[])||[]
  invalidate()
}
async function open(subject,id){
  code.value=subject
  templates.value=[]
  select(null)
  query.value=''
  category.value='全部'
  templates.value=await api.runnableFlows(subject)
  if(!id)return
  const template=templates.value.find(t=>t.id===id)
  if(!template)throw Error('未找到该模板版本，请重新选择。')
  select(template)
}
onMounted(()=>run('load',async()=>{
  const target=handoff.takeRunner()
  const allowed=new Set([...props.grants.operators,...props.grants.publishers])
  codes.value=[...allowed]
  if(codes.value.length)await open(target?.code||codes.value[0],target?.id)
}))
function append(i,list){
  over.value=-1
  if(busy.value||!list.length)return
  const incoming=Array.from(list)
  error.value=sourceProblem([...files.value,...incoming])
  if(error.value)return
  groups.value[i].push(...incoming)
  invalidate()
}
function form(){
  const body=new FormData()
  body.set('code',code.value)
  if(ruleSummary.value)body.set('overrides',JSON.stringify(overrides.value))
  groups.value.forEach((group,i)=>group.forEach(f=>body.append('source'+i,f)))
  return body
}
function exportDiagnosis(){
  return run('checklist',()=>api.runFlowDiagnoseExport(selected.value.id,form()))
}
function proceedToPreview(){
  collapsed.value=true
  return trial()
}
function adoptIssueAction(action){
  if(action.kind==='EXCLUDE_GROUPS')return recalculate(excludeGroups(overrides.value,action.groupKeys))
}
function applyFixes(){
  return recalculate(mergeFixes(overrides.value,diagnosis.value.fixes.filter(f=>chosen.value.includes(f.id))))
}
async function recalculate(rules){
  if(!exporting.value)job.value=null
  result.value=null
  overrides.value=rules
  await trial(0,false)
  // Refresh even after a partial repair, keeping the original card in place until the response arrives.
  const trialError=error.value
  await diagnose(true)
  if(trialError&&!error.value&&diagnosis.value?.status!=='ERROR')error.value=trialError
}
function diagnose(afterFix=false){
  return run('diagnose',async()=>{
    try{diagnosis.value=await api.runFlowDiagnose(selected.value.id,form())}
    catch(e){if(afterFix)diagnosis.value=null;throw e}
    chosen.value=(diagnosis.value.fixes||[]).map(f=>f.id)
    collapsed.value=false
    await nextTick()
    report.value?.scrollIntoView({block:afterFix&&result.value?'center':'start'})
  })
}
function trial(index=0,scroll=true){
  return run('trial',async()=>{
    trialFailed.value=true
    const body=form()
    body.set('previewIndex',index)
    const data=await previewOnce(body,data=>api.runFlowTrial(selected.value.id,data),selected.value)
    if(data.error||!data.workbook)throw Error(data.error||'未能生成预览，请核对数据文件。')
    trialFailed.value=false
    result.value=data
    await nextTick()
    if(scroll)preview.value?.scrollIntoView({block:'start'})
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
  <FlowTransfer/>
  <TemplateDiff ref="compareModal"/>
  <dialog ref="grantModal" class="lifecycle" aria-label="权限设置" @close="error=''">
    <form v-if="permissions" @submit.prevent="savePermissions">
      <h2>权限设置 · {{permissions.templateName}}</h2>
      <small>所有者 {{permissions.ownerName}} · 对全部版本生效</small>
      <label>可见范围<select v-model="permissions.visibility">
        <option v-for="(label,key) in visibilityLabels" :key="key" :value="key">{{label}}</option>
      </select></label>
      <p v-if="permissions.visibility==='PRIVATE'">仅所有者和管理员可访问。已选成员的授权暂不生效。</p>
      <template v-else>
        <small>{{permissions.visibility==='SHARED'?'主体内全员均可使用，可指定协同编辑者。':'勾选可使用或协同编辑的成员。'}}</small>
        <div v-for="m in members" :key="m.username" class="line">
          <label class="member"><input type="checkbox" v-model="m.selected">{{m.displayName}} ({{m.username}}) · {{roles[m.role]}}</label>
          <select :aria-label="m.username+' 权限'" v-model="m.permission" :disabled="!m.selected">
            <option value="USE">仅使用</option><option v-if="m.role!=='OPERATOR'" value="EDIT">协同编辑</option>
          </select>
        </div>
        <small v-if="!members.length">暂无可授权成员</small>
      </template>
      <p v-if="error" role="alert">{{error}}</p>
      <footer class="cluster"><button type="button" @click="grantModal.close()">取消</button><button class="primary" :disabled="!!busy">保存权限</button></footer>
    </form>
  </dialog>
  <dialog ref="editModal" class="lifecycle" aria-labelledby="action-title" @close="dismiss">
    <form v-if="draft" @submit.prevent="commit">
      <template v-if="action==='clone'">
        <h2 id="action-title">克隆模板</h2>
        <label>新模板名称<input v-model.trim="draft.name" required maxlength="80"></label>
        <label>可见范围<select v-model="draft.visibility">
          <option v-for="(label,key) in visibilityLabels" :key="key" :value="key">{{label}}</option>
        </select></label>
        <label>模板简介<textarea v-model.trim="draft.description" rows="3" maxlength="400"></textarea></label>
      </template>
      <template v-else>
        <h2 id="action-title">回滚至 v{{draft.revision}}</h2>
        <p>将沿用此版的规则、版式和可见范围，发布为新版本。所有历史版本均会保留。</p>
        <label>回滚说明（选填）<textarea v-model.trim="draft.changeNote" rows="3" maxlength="500" :placeholder="'回滚至 v'+draft.revision"></textarea></label>
      </template>
      <p role="alert" v-if="error" class="problem">{{error}}</p>
      <footer class="cluster">
        <button type="button" :disabled="!!busy" @click="editModal.close()">取消</button>
        <button class="primary" :disabled="!!busy||!draft.name">{{action==='clone'?'确认克隆':'确认回滚'}}</button>
      </footer>
    </form>
  </dialog>
  <p v-if="notice" class="feedback" role="status">{{notice}}</p>
  <FlowJob v-if="job&&!result" :job="job" @cancel="cancel" @dismiss="job=null"/>
  <div v-if="!selected" class="market">
    <header class="line">
      <div>
        <h1>模板市场</h1>
        <p>选择已发布的业务模板，上传本期数据即可一键体检、预览与导出。</p>
      </div>
      <div class="cluster">
        <select v-if="codes.length>1" aria-label="运行主体" :disabled="!!busy" :value="code"
          @change="run('load',()=>open($event.target.value))">
          <option v-for="c in codes" :key="c">{{c}}</option>
        </select>
        <button v-if="publisher" class="primary" :disabled="!!busy" @click="handoff.toStudio({code})">＋ 设计新模板</button>
      </div>
    </header>
    <p v-if="error" class="problem" role="alert">{{error}}</p>
    <div v-if="busy==='load'" class="intro" role="status">正在读取模板…</div>
    <template v-else>
      <div class="cluster filters">
        <input class="search-box" v-model="query" type="search" aria-label="搜索模板" placeholder="搜索模板名称、简介或创建人">
        <div class="cluster" role="group" aria-label="模板分类">
          <button v-for="label in Object.keys(filters).filter(k=>publisher||k!=='已归档')" :key="label" :aria-pressed="category===label" :disabled="!!busy" @click="filterMarket(label)">{{label}}</button>
        </div>
      </div>
      <div v-if="cards.length" class="market-grid" :inert="!!busy">
        <article class="market-card" v-for="t in cards" :key="t.id">
          <div class="cluster">
            <span class="tile"><FlowIcon name="sources"/></span>
            <h3>{{t.name}}</h3><span class="pill">v{{t.revision}}</span>
            <span class="pill scope">{{visibilityLabels[t.visibility]}}</span>
          </div>
          <p class="description"><span v-if="t.archived" class="pill">已归档</span> {{t.description||t.changeNote||'上传本期数据，按已保存的规则生成工作簿。'}}</p>
          <div class="cluster sources"><span v-for="source in t.sources" :key="source.name">{{source.name}}</span></div>
          <div class="cluster badges"><span v-for="tag in capabilities(t)" :key="tag">{{tag}}</span></div>
          <footer class="line">
            <small>{{t.createdByName}} · <time>{{timestamp(t.createdAt).slice(0,10)}}</time></small>
            <div class="cluster">
              <template v-if="t.archived">
                <button class="link" @click="select(t)">查看详情</button>
                <button v-if="publisher&&t.canManage" class="link danger" :disabled="!!busy" @click="remove(t)">删除</button>
                <button v-if="publisher&&t.canManage" class="primary" :disabled="!!busy" @click="archive(t)">恢复启用</button>
              </template>
              <template v-else>
                <button class="link" v-if="publisher&&t.canEdit" @click="handoff.toStudio({code,id:t.id})">编辑</button>
                <button class="primary" @click="select(t)">开始使用</button>
              </template>
            </div>
          </footer>
        </article>
      </div>
      <div class="intro" v-else-if="templates.length||category==='已归档'">
        <p>没有符合条件的模板</p>
        <button class="link" @click="query='';category='全部'">清除筛选</button>
      </div>
      <div class="intro" v-else-if="!error">
        <FlowIcon name="sources"/>
        <h2>还没有已保存的模板</h2>
        <p>在「Excel 合成」中设计并保存模板后，就可以在这里上传新数据，生成结果。</p>
        <button v-if="publisher" class="primary" @click="handoff.toStudio({code})">前往 Excel 合成创建模板</button>
      </div>
    </template>
  </div>
  <div class="stage" v-else :key="'run-'+selected.id">
    <header :inert="!!busy">
      <button class="link back" :disabled="!!busy" @click="showMarket">← 返回模板市场</button>
      <div class="line">
        <div class="cluster">
          <h1>{{selected.name}}</h1><span class="pill" v-if="selected.archived">已归档</span>
          <select :disabled="!!busy" aria-label="模板版本" :value="selected.id"
            @change="select(versions.find(t=>t.id===Number($event.target.value)))">
            <option v-for="(t,i) in versions" :key="t.id" :value="t.id">v{{t.revision}}{{i===0?' (最新)':''}}</option>
          </select>
        </div>
        <div class="cluster">
          <button v-if="selected.hasLayout" :disabled="!!busy" @click="run('layout',()=>api.runFlowLayout(selected.id,code))"><FlowIcon name="download"/>下载参考版式</button>
          <button v-if="publisher&&selected.canEdit&&!selected.archived" :disabled="!!busy" @click="handoff.toStudio({code,id:selected.id})"><FlowIcon name="edit"/>在设计台编辑</button>
          <template v-if="publisher">
            <button :disabled="!!busy" @click="edit(selected,'clone')">克隆</button>
          </template>
          <template v-if="publisher&&selected.canManage">
            <button :disabled="!!busy" @click="openPermissions">权限设置</button>
            <button :disabled="!!busy" @click="archive(selected)">{{selected.archived?'恢复':'归档'}}</button>
            <button class="danger" :disabled="!!busy" @click="remove(selected)">删除</button>
          </template>
        </div>
      </div>
      <div class="cluster badges">
        <span v-for="tag in capabilities(selected)" :key="tag">{{tag}}</span>
        <small>{{author(selected)}}</small>
      </div>
      <p v-if="selected.description">{{selected.description}}</p>
      <details>
        <summary>查看模板说明与输入要求</summary>
        <p v-if="selected.instructions" class="instructions">{{selected.instructions}}</p>
        <p v-if="selected.split">按「{{selected.splitField}}」分文件</p>
        <p v-for="s in selected.sources" :key="s.name">{{s.name}} · {{requirement(s)}}</p>
      </details>
    </header>
    <section class="release">
      <p><strong>v{{selected.revision}} 变更说明：</strong>{{selected.changeNote||'未填写'}}</p>
      <details>
        <summary>查看历史版本（{{versions.length}} 个版本）</summary>
        <div class="cluster history-row" v-for="(t,i) in versions" :key="t.id">
          <button class="link" :aria-current="t.id===selected.id" :disabled="!!busy||t.id===selected.id" @click="select(t)">v{{t.revision}}</button>
          <small>{{author(t)}}</small><span>{{t.changeNote||'未填写'}}</span>
          <button v-if="versions[i+1]" class="link" :disabled="!!busy" @click="compare(t,versions[i+1])">对比上一版</button>
          <button v-else-if="i" class="link" :disabled="!!busy" @click="compare(versions[0],t)">与最新版对比</button>
          <button v-if="i&&publisher&&t.canEdit&&!t.archived" class="link" :disabled="!!busy" @click="edit(t,'rollback')">回滚此版</button>
        </div>
      </details>
    </section>

    <section v-if="!selected.archived" class="card">
      <div class="line">
        <h2><span class="number">1</span>上传本期数据文件</h2>
        <small>每份 ≤ 50 MB · 合计 ≤ 100 MB · 支持 .xlsx / .xls / .csv</small>
      </div>
      <div class="slots" :inert="!!busy">
        <div v-for="(s,i) in selected.sources" :key="s.name" class="slot">
          <div class="cluster">
            <span class="pill">{{String(i+1).padStart(2,'0')}}</span>
            <strong>{{s.name}}</strong><small>{{requirement(s)}}</small>
          </div>
          <label class="zone" :class="{over:over===i,filled:groups[i].length}"
            @dragover.prevent="over=i" @dragleave="over=-1" @drop.prevent="append(i,$event.dataTransfer.files)">
            <input class="sr-file" type="file" accept=".xlsx,.xls,.csv" multiple :aria-label="'上传 '+s.name"
              @change="append(i,$event.target.files);$event.target.value=''">
            <FlowIcon name="download"/>{{groups[i].length?'继续添加同结构文件':'选择或拖入数据文件'}}
          </label>
          <div class="file" v-for="(file,j) in groups[i]" :key="j">
            <FlowIcon name="sources"/><span>{{file.name}}</span><small>{{size(file)}}</small>
            <button class="link" :aria-label="'移除 '+file.name" @click="groups[i].splice(j,1);invalidate()">移除</button>
          </div>
        </div>
      </div>
      <div v-if="ruleSummary" class="line runtime" role="status">
        <span>已启用本次运行清洗规则：{{ruleSummary}}</span>
        <button class="link" :disabled="!!busy" @click="invalidate">清除清洗规则</button>
      </div>
      <div class="line upload-footer">
        <small>{{files.length?'已选 '+files.length+' 份文件':'同一数据源可追加多份表头相同的文件'}} · <MaskingRules :disabled="!!busy" @unauthorized="emit('unauthorized',$event)"/></small>
        <div class="cluster">
          <button v-if="files.length" class="link" :disabled="!!busy" @click="select(selected)">清空文件</button>
          <button title="AI 数据体检" class="diagnose" :disabled="!!busy||!ready" @click="diagnose()"><FlowIcon name="sparkle"/>{{busy==='diagnose'?'检查中…':'AI 检查数据'}}</button>
          <button class="primary" :disabled="!!busy||!ready" @click="trial()"><FlowIcon name="trial"/>{{busy==='trial'?'试算中…':'开始试算并预览'}}</button>
        </div>
      </div>
    </section>
    <p ref="alert" v-if="error&&!editModal?.open&&!grantModal?.open" class="line problem" role="alert">
      {{error}}
      <button class="link" v-if="trialFailed&&ready" :disabled="!!busy" @click="diagnose()"><FlowIcon name="sparkle"/>用 AI 诊断原因</button>
    </p>
    <section class="card diagnosis" v-if="diagnosis" ref="report" aria-live="polite">
      <div class="line">
        <div class="cluster">
          <h2 :class="['success',diagnosis.status.toLowerCase()]">{{verdict}}</h2>
          <span class="pill">{{diagnosis.aiUsed?'AI 体检 · '+diagnosis.modelName:'本地规则引擎'}}</span>
        </div>
        <div class="cluster report-actions">
          <button v-if="diagnosis.issues?.length" :disabled="!!busy" @click="exportDiagnosis">
            <FlowIcon name="download"/>{{busy==='checklist'?'正在导出…':'导出核对清单 (.xlsx)'}}
          </button>
          <button v-if="!collapsed&&diagnosis.status==='WARN'" class="diagnose" :disabled="!!busy" @click="proceedToPreview">
            <FlowIcon name="trial"/>已知晓，继续试算预览
          </button>
          <button class="link" :aria-expanded="!collapsed" @click="collapsed=!collapsed">{{collapsed?'展开':'收起'}}</button>
        </div>
      </div>
      <div v-show="!collapsed">
        <p>{{diagnosis.summary}}</p>
        <div v-if="overview" class="panorama">
          <div class="cluster kpis">
            <span>共 {{overview.fileCount}} 份文件</span>
            <template v-if="overview.groupCount">
              <span>拆分 {{overview.groupCount}} 组</span>
              <span v-if="overview.funnel.filter(s=>s.kind==='SOURCE').length>1" :class="{complete:overview.matchedGroups===overview.groupCount}">
                跨表匹配 {{overview.matchedGroups}} / {{overview.groupCount}}
              </span>
              <template v-if="overview.reconciledGroups!=null">
                <span v-if="overview.reconciledGroups===overview.groupCount" class="complete">勾稽一致 {{overview.groupCount}} / {{overview.groupCount}}</span>
                <span v-else class="warn">勾稽差异 {{overview.groupCount-overview.reconciledGroups}} 组</span>
              </template>
            </template>
          </div>
          <details class="funnel" v-if="overview.funnel.length">
            <summary>查看处理漏斗与分支覆盖 · {{overview.funnel.length}} 步</summary>
            <div v-for="stage in overview.funnel" :key="stage.name" class="stage-stat">
              <span>{{({SOURCE:'来源',STEP:'加工',BRANCH:'分支'})[stage.kind]}}</span>
              <strong>{{stage.name}}</strong>
              <span class="rows">{{stage.rows}} 行</span>
              <span><b v-if="stage.delta!=null" class="delta">{{stage.delta>0?'+':''}}{{stage.delta}} 行</b></span>
              <span v-if="stage.note" class="coverage">{{stage.note}}</span>
            </div>
          </details>
        </div>
        <small v-if="diagnosis.note">{{diagnosis.note}}</small>
        <div v-if="diagnosis.fixes?.length" class="fix-list">
          <h3>可一键修复（{{diagnosis.fixes.length}} 项）</h3>
          <label v-for="fix in diagnosis.fixes" :key="fix.id">
            <input type="checkbox" :value="fix.id" v-model="chosen" :disabled="!!busy">
            <span><strong>{{fix.label}}</strong><small>{{fix.detail}}</small></span>
          </label>
          <div class="line">
            <small>仅对本次运行生效，原文件和模板保持不变。</small>
            <button class="primary" :disabled="!!busy||!chosen.length" @click="applyFixes">应用选中修复并重新试算</button>
          </div>
        </div>
        <article v-for="(issue,i) in diagnosis.issues" :key="i" :class="['issue',issue.severity]">
          <div class="cluster"><strong>{{issue.title}}</strong><small>{{issue.location}}</small></div>
          <p>{{issue.detail}}</p>
          <template v-if="issue.items?.length">
            <div class="cluster causes">
              <small v-if="issue.items.length===50">明细最多展示 50 项</small>
              <span v-for="category in evidenceSummary(issue.items)" :key="category">{{category}}</span>
            </div>
            <details class="evidence" :open="issue.items.length<=5">
              <summary>查看受影响明细（{{issue.items.length}} 项）</summary>
              <div class="evidence-scroll" tabindex="0" role="region" :aria-label="issue.title+'明细'">
                <table :aria-label="issue.title">
                  <thead><tr><th>分组键</th><th>对应文件/分组</th><th>根因 / 核对明细</th><th>指标</th></tr></thead>
                  <tbody>
                    <tr v-for="item in issue.items" :key="item.key">
                      <td>{{item.key}}</td><td>{{item.label}}</td><td>{{item.detail}}</td><td>{{item.metric}}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </details>
          </template>
          <div class="fix"><strong>修复建议</strong> {{issue.suggestion}}</div>
          <div class="line adopt" v-if="issue.action?.kind==='EXCLUDE_GROUPS'">
            <small>{{issue.action.detail}}</small>
            <button class="primary" :disabled="!!busy||exporting" @click="adoptIssueAction(issue.action)">{{issue.action.label}}</button>
          </div>
        </article>
      </div>
    </section>

    <section ref="preview" v-if="result" class="card results">
      <div class="line">
        <div class="cluster">
          <h2><span class="number">2</span>生成结果与预览</h2>
          <span class="success" role="status">试算通过 · 共 {{selected.split?result.files.length+' 份文件':result.workbook.sheets.length+' 张工作表'}}</span>
        </div>
        <button class="primary" :disabled="!!busy||exporting" @click="run('export',()=>submit(api.flowRunJobCreate(selected.id,form())))">
          <FlowIcon name="download"/>{{selected.split?'导出 ZIP':'导出 Excel'}}
        </button>
      </div>
      <FlowJob v-if="job" :job="job" @cancel="cancel" @dismiss="job=null"/>
      <p v-if="selected.serialRule" class="serial-note">流水号以导出为准。每次导出都会分配新号码，原文件可从<a href="#history">运行记录</a>下载。</p>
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
.serial-note{color:var(--secondary);margin-bottom:12px;font-size:12px}
.serial-note a{color:var(--green)}
.runner{overflow-wrap:anywhere}
.line,.cluster,.runner h2,.runner button,.file,.zone{display:flex;align-items:center;gap:8px}
.line,.cluster{flex-wrap:wrap;min-width:0}
.line{justify-content:space-between}
.runner header p,.description,.issue p{color:var(--secondary);margin-top:6px}
.runner small{color:#607269}
.runner select{min-width:0;max-width:100%;text-overflow:ellipsis}
.runner select,.stage header button:not(.link){height:32px;color:var(--secondary);font-size:12px}
.filters{gap:20px;margin:24px 0 20px;border-block:var(--edge);padding:14px 0}
.filters .search-box{width:min(100%,310px)}
.filters .cluster{gap:4px}
.filters button{background:transparent;border:0;border-radius:20px;height:32px;color:var(--secondary)}
.filters button[aria-pressed=true]{background:var(--soft);color:var(--green);font-weight:600}
.market-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,310px),1fr));gap:16px}
.market-card{display:flex;flex-direction:column;min-width:0;border:var(--edge);padding:18px;border-radius:12px;box-shadow:0 2px 5px #10201906;transition:box-shadow .16s,border-color .16s}
.market-card:hover,.market-card:focus-within{border-color:var(--accent-border);box-shadow:0 4px 16px #1020190d}
.market-card h3{margin:0;font-size:16px;flex:0 1 auto;max-width:100%}
.market-card .scope{margin-left:auto;color:var(--green);background:var(--soft)}
.tile{display:grid;place-items:center;background:var(--soft);color:var(--green);width:34px;height:34px;border-radius:9px}
.tile svg{width:20px;height:20px}
.description{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden;min-height:3.1em;margin:14px 0}
.sources{gap:5px;margin-bottom:auto}
.sources span{border:var(--edge);padding:2px 7px;border-radius:5px;font-size:12px;color:var(--green)}
.market-card footer{border-top:var(--edge);padding-top:14px;gap:6px}
.market-card footer .cluster{margin-left:auto;gap:4px}
.market-card footer time{white-space:nowrap}
.market-card footer button.primary{height:32px;padding:0 12px}
.stage .back{margin:0 0 12px -6px}
.release{padding:12px 16px;margin-top:16px;background:#f6f9f7;border-radius:9px;white-space:pre-wrap}
.release details{margin-top:6px}
.history-row{padding:8px 0;margin-top:6px;border-top:var(--edge)}
.history-row span{white-space:pre-wrap;flex:1 1 120px;min-width:0}
.runner .stage header button.danger,.runner button.danger{color:#a2452c}
.feedback{color:var(--green);margin-bottom:12px}
.lifecycle{color:inherit;width:min(460px,calc(100% - 24px));border:var(--edge);border-radius:14px;padding:22px;max-height:90dvh}
.lifecycle::backdrop{background:#10201952}
.lifecycle form,.lifecycle label{display:grid;grid-template-columns:minmax(0,1fr);gap:16px}
.lifecycle label{gap:5px}
.lifecycle label.member{display:flex;align-items:center;overflow-wrap:anywhere}
.lifecycle textarea{resize:vertical;border:1px solid var(--border-input);padding:10px;border-radius:6px;font:inherit}
.lifecycle footer{justify-content:flex-end}
.runner button.diagnose{color:var(--green);background:#f3faf6;border-color:var(--accent-border);font-weight:550}
.runner button.diagnose:hover{background:var(--soft)}
.diagnosis{scroll-margin-top:110px;min-width:0;font-variant-numeric:tabular-nums}
.report-actions,.adopt{max-width:100%}
.adopt{margin-top:10px;color:#0f6b48}
.adopt small{flex:1 1 230px}
.adopt button,.report-actions button{justify-content:center;max-width:100%;white-space:normal;line-height:1.5;height:auto;min-height:36px;padding-block:7px}
.adopt button.primary{background:#0f6b48;border-color:#0f6b48}
.adopt button.primary:hover{background:#09462f}
.panorama{margin:12px 0}
.kpis span,.causes span,.delta{background:#f0f4f3;color:#40564e;padding:4px 9px;border-radius:6px;font-size:12px;font-weight:550}
.kpis .complete,.delta{background:#e7f5ed;color:#0f6b48}
.diagnosis details summary{color:#0f6b48;font-size:13px;font-weight:550;padding:3px 0;max-width:100%;transition:color .15s}
.diagnosis details summary:hover{color:#09462f;text-decoration:underline}
.funnel{border-block:var(--edge);padding:6px 0}
.stage-stat{display:grid;align-items:center;grid-template-columns:36px minmax(0,1fr) 84px 84px 144px;gap:10px;padding:6px 10px;border-top:1px solid #edf1ef}
.stage-stat strong{color:var(--ink);font-weight:500}
.rows{text-align:right}
.delta{padding:2px 6px;display:inline-block}
.coverage{color:#0f6b48}
.causes{margin-top:9px}
.causes span{padding:2px 8px;border-radius:99px;background:white;border:1px solid #e4e9e6}
.evidence-scroll{margin-top:6px;max-height:280px;overflow:auto;border:var(--edge);border-radius:7px;background:white}
.evidence table{width:100%;min-width:710px;border-collapse:collapse;text-align:left;font-size:13px;color:#34463f}
.evidence th,.evidence td{padding:8px 12px}
.evidence th{position:sticky;top:0;background:#f2f6f4;font-weight:550}
.evidence td{border-top:1px solid #edf1ef}
.evidence tr:hover td{background:#f7fbf9}
.evidence :is(th,td):first-child{width:13%}
.evidence :is(th,td):nth-child(2){width:28%}
.evidence :is(th,td):last-child{text-align:right;width:16%;font-weight:550}
@media(max-width:640px){
  .report-actions{width:100%;display:grid;grid-template-columns:minmax(0,1fr) auto}
  .report-actions .diagnose{grid-row:2;grid-column:1/-1}
  .adopt button{width:100%}
  .evidence-scroll{max-height:360px}
  .evidence table,.evidence tbody{display:block;min-width:0}
  .evidence thead{position:absolute;clip-path:inset(50%);width:1px;height:1px;overflow:hidden}
  .evidence tbody tr{display:grid;grid-template-columns:minmax(0,1fr) auto;gap:4px 8px;padding:10px}
  .evidence tr+tr{border-top:var(--edge)}
  .evidence tbody td:nth-child(n){width:auto;min-width:0;padding:0;border:0}
  .evidence td:first-child{font-weight:600}
  .evidence td:nth-child(2),.evidence td:nth-child(3){grid-column:1/-1}
  .evidence td:nth-child(2){color:var(--secondary);font-size:12px}
  .evidence td:last-child{grid-area:1/2;color:#8c550d}
  .stage-stat{grid-template-columns:26px minmax(0,1fr) auto auto;padding:6px 0;gap:4px 8px}
  .coverage{grid-column:2/-1}
  .diagnosis .issue{padding:12px 10px}
  .kpis{display:grid;grid-template-columns:repeat(2,minmax(0,1fr))}
  .kpis span{text-align:center;padding-inline:3px}
}
.runtime,.fix-list{background:#f3faf6;border:1px solid var(--accent-border);padding:12px 16px;border-radius:9px;margin:12px 0;color:#0f6b48}
.runtime{font-size:13px;padding:8px 12px}
.runtime span{min-width:0}
.fix-list h3{font-size:15px;margin:0 0 6px}
.fix-list label{display:flex;align-items:baseline;gap:10px;padding:9px 0;cursor:pointer;color:var(--ink)}
.fix-list label+label,.fix-list .line{border-top:1px solid #d9e9df}
.fix-list input{width:15px;height:15px;accent-color:#0f6b48;flex:none;align-self:flex-start;margin:3px 0 0}
.fix-list small{display:block;line-height:1.6;margin-top:2px}
.fix-list .line{padding-top:12px}
@media(max-width:540px){.fix-list .primary{width:100%;justify-content:center}}
.diagnosis p{margin:9px 0 4px}
.issue{border-radius:9px;background:#f2f9f5;color:var(--green);padding:14px 16px;margin-top:12px}
.diagnosis .error{background:#fff3ed;color:#963e25}
.diagnosis .warn{background:#fff7e6;color:#8c550d}
.issue small{color:inherit}
.fix{background:#ffffffd9;padding:9px 12px;margin-top:10px;border-radius:6px}
.fix strong{margin-right:6px}
.file svg{color:var(--green);flex:none}
.slot strong{font-size:13.5px;font-weight:600}
.pill,.badges span,.success{border-radius:6px;background:#edf2ef;color:var(--secondary);padding:3px 8px;font-size:12px}
.pill{border-radius:99px;font-size:11px;font-weight:600;padding:2px 8px}
.intro{min-height:340px;display:grid;place-content:center;justify-items:center;gap:14px;padding:32px;text-align:center}
.intro svg{width:34px;height:34px;color:var(--green)}
.intro p{max-width:350px;color:var(--secondary)}
.badges{margin:12px 0;gap:6px}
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
  .filters{gap:10px}
  .filters button{font-size:12px;padding:0 7px}
  .market-card{padding:15px}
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
  .upload-footer .cluster{display:contents}
  .upload-footer .diagnose,.upload-footer .primary{flex:1 1 auto;justify-content:center;padding-inline:8px}
  .upload-footer small{flex:1 1 65%}
  .picker select{width:100%}
}
</style>
