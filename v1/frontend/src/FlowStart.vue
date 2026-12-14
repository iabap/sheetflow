<script setup>
import {computed,inject,ref,watch} from 'vue'
import {api} from './api.js'
import {examples,blank,masterGoal,clone} from './flow.js'
import {arrange,importPlan} from './flowImport.js'
const handoff=inject('flowHandoff')
const props=defineProps({code:String,saved:Array,busy:String})
const emit=defineEmits(['begin','open','dirty','unauthorized'])
const rows=ref([]),goal=ref(''),layout=ref(null),reading=ref(false),problem=ref(''),over=ref(false)
const sample=ref(false),reuse=ref(false)
const caseGoal=masterGoal
const revisionGoal='把「计算未开票」这一步改为 Excel 公式，未开票金额等于合同金额减已开票金额并四舍五入到两位小数。沿用现有步骤名、列名、模板标注和每位客户一份的规则。'
function setReuse(value){
  reuse.value=value
  if([caseGoal,revisionGoal].includes(goal.value))goal.value=value?revisionGoal:caseGoal
}
function resetSample(){
  if(sample.value)setReuse(false)
  sample.value=false
}
const selected=computed(()=>rows.value.filter(r=>r.enabled))
const dirty=computed(()=>!!(rows.value.length||goal.value.trim()||layout.value||reading.value))
const locked=computed(()=>!!props.busy||reading.value)
const titles={master:'导入底稿 + SAP FBL5N 明细账 + master.xlsx · AI 自然语言配置全流程，预览 3 张表',sales:'合并两个月订单，关联回款与客户名册',stock:'筛选低库存商品，计算补货数量',confirmation:'合并部门底稿，按合同汇总开票金额',
  statement:'分组命名、两段动态明细，打包下载 3 份文件'}
watch(dirty,v=>emit('dirty',v))
function fail(e){
  if(e.status===401)emit('unauthorized',e.message)
  problem.value=e.message
}
async function read(files){
  over.value=false
  if(!files.length||locked.value)return
  resetSample()
  const used=[...new Set(rows.value.map(r=>r.file)),...files]
  problem.value=''
  if(used.length>32||used.reduce((n,f)=>n+f.size,0)>15*1024*1024){problem.value='一次最多 32 份数据文件，合计 15 MB';return}
  reading.value=true
  const errors=[]
  try{
    for(const file of files){
      if(!file.size||file.size>5242880||!/[.]xlsx$/i.test(file.name)){errors.push(file.name+' 不是有效的 .xlsx 或超过 5 MB');continue}
      try{
        const sheets=await api.inspectSource(props.code,file)
        const extra=sheets.map((s,index)=>({...s,index,file,multiple:sheets.length>1,enabled:!s.hidden&&!s.warning}))
        const previous=rows.value.map(r=>({...r}))
        arrange([...previous,...extra],true)
        for(const row of extra){
          const match=previous.findIndex(r=>r.name===row.name)
          if(match>=0)row.name=rows.value[match].name
        }
        rows.value.push(...extra)
      }catch(e){
        if(e.status===401){fail(e);return}
        errors.push(file.name+' · '+e.message)
      }
    }
    problem.value=errors.join('。')
  }finally{reading.value=false}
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
  if(!file)return
  reading.value=true;problem.value=''
  try{
    if(!/[.]xlsx$/i.test(file.name)||!file.size||file.size>5242880)throw Error('请选择不超过 5 MB 的 .xlsx 版式')
    resetSample()
    layout.value={file,...await api.inspectLayout(props.code,file)}
  }catch(e){fail(e)}
  finally{reading.value=false}
}
async function stageMaster(){
  if(dirty.value&&!confirm('用案例文件替换本页已选资料和要求？'))return
  reading.value=true
  try{
    const example=examples.master
    const files=await Promise.all(example.files.flat().map(([key,label])=>api.flowExample(props.code,key,label)))
    const file=await api.flowExample(props.code,'master','master')
    const inspected=await api.inspectLayout(props.code,file)
    rows.value=[];layout.value={file,...inspected};goal.value=caseGoal
    reading.value=false
    await read(files)
    sample.value=rows.value.length===files.length&&!problem.value
    setReuse(false)
  }catch(e){fail(e)}
  finally{reading.value=false}
}
function begin(ai){
  try{
    problem.value=''
    const inputs=rows.value.length?importPlan(rows.value):{plan:blank(),groups:[[]]}
    if(reuse.value)inputs.plan={...clone(examples.master.plan),sources:inputs.plan.sources}
    emit('begin',{...inputs,layout:layout.value,goal:goal.value.trim(),ai,reference:reuse.value,sampleTitle:sample.value?examples.master.title:''})
  }catch(e){fail(e)}
}
</script>

<template>
<div class="start" :inert="!!busy">
  <section class="intake">
    <h1>合并、整理和生成 Excel 报表</h1>
    <p>上传数据和可选的输出模板，描述想要的结果。核对助手建议的规则，再预览和导出。</p>
    <fieldset :disabled="locked">
      <label class="dropzone" :class="{over,compact:rows.length}" @dragover.prevent="over=true" @dragleave="over=false" @drop.prevent="read([...$event.dataTransfer.files])">
        <input class="sr-file" type="file" multiple accept=".xlsx" aria-label="批量导入数据文件" @change="read([...$event.target.files]);$event.target.value=''">
        <svg v-if="!rows.length" width="166" height="78" viewBox="0 0 166 78" fill="none" aria-hidden="true">
          <g stroke="#91baa9" stroke-width="1.4"><path d="M45 20h17q8 0 8 9v20q0 9-8 9H45M70 39h34m-6-6 6 6-6 6"/>
          <g fill="white"><rect x="9" y="4" width="38" height="30" rx="5"/><rect x="9" y="44" width="38" height="30" rx="5"/></g>
          <path d="M10 14h36M10 24h36M21 14v19M33 14v19M10 54h36M10 64h36M21 54v19M33 54v19"/>
          <circle cx="70" cy="39" r="3" fill="#167052" stroke="none"/></g>
          <rect x="114" y="10" width="43" height="57" rx="5" fill="#e4f4ec" stroke="#318567" stroke-width="1.5"/>
          <path d="M121 21h29M121 29h29M121 37h29M121 45h29M121 53h29M134 22v30" stroke="#83b89e"/>
          <rect x="106" y="27" width="25" height="25" rx="4" fill="#127450"/><path d="m114 34 9 11m-9 0 9-11" stroke="white" stroke-width="2.3"/>
        </svg>
        <b>{{reading?'正在识别工作表…':rows.length?'＋ 继续添加数据文件':'拖入 Excel 数据文件，或点击选择'}}</b>
        <small v-if="!rows.length">支持多选 .xlsx · 最多 32 份 · 单份 5 MB · 合计 15 MB</small>
      </label>
      <div v-if="rows.length" class="mapping" @change="resetSample" @click="$event.target.closest('button')&&resetSample()">
        <header><b>已选 {{selected.length}} / {{rows.length}} 张表</b>
          <button class="link" @click="arrange(rows,true)">同结构合并</button>
          <button class="link" @click="arrange(rows,false)">各建数据源</button>
        </header>
        <small>相同名称的表将合并为一个数据源。要分开处理，请给它们起不同的名字。</small>
        <div v-for="(r,i) in rows" :key="i" class="entry">
          <label><input type="checkbox" v-model="r.enabled" :aria-label="'使用 '+r.file.name+' '+r.sheet">
            <span>{{r.file.name}}<small>{{r.sheet}}{{r.hidden?' · 隐藏表':''}}</small></span></label>
          <label>表头行<input :aria-label="'表头行 '+(i+1)" type="number" min="1" max="100" :value="r.header" @change="changeHeader(r,$event.target.value);$event.target.value=r.header"></label>
          <label>数据源<input v-model="r.name" :aria-label="'数据源 '+(i+1)" maxlength="80"></label>
          <button class="link" @click="rows.splice(i,1)">移除</button>
          <small v-if="r.warning" class="bad">{{r.warning}}</small>
          <small v-else class="fields"><span v-for="(field,j) in r.fields" :key="j">{{field}}</span></small>
        </div>
      </div>
      <div v-if="sample" class="sample">
        <label><input type="checkbox" :checked="reuse" @change="setReuse($event.target.checked)"> 沿用案例的 9 步加工和 16 处标注</label>
        <p>{{reuse?'助手会在预设规则上提出修改。取消勾选可让助手从空白方案开始。':'助手将根据表头、模板和要求重新设计方案，请逐项核对。'}}</p>
      </div>
      <label class="goal">希望得到什么结果？
        <textarea v-model="goal" aria-label="处理要求" rows="3" maxlength="1300" placeholder="例如，按客户汇总订单和回款，计算未收款，按金额从高到低排列。"></textarea>
      </label>
      <div class="options">
        <label class="layout-choice"><input class="sr-file" type="file" accept=".xlsx" aria-label="添加输出模板" @change="pickLayout($event.target.files[0]);$event.target.value=''">
          {{layout?layout.file.name:'＋ 上传 Excel 模板'}} </label>
        <button v-if="layout" class="link" @click="layout=null;resetSample()">移除版式</button>
        <small v-else>可选，默认导出多工作表文件</small>
      </div>
      <p v-if="layout?.removed.length" class="bad">版式包含 {{layout.removed.length}} 个不支持的公式，导入后请检查被移除的位置。</p>
      <p v-if="problem" role="alert" class="bad">{{problem}}</p>
      <div class="begin">
        <button :disabled="!selected.length&&(!layout||!!rows.length)" @click="begin(false)">{{layout&&!rows.length?'先查看模板':'手动配置'}}</button>
        <button class="primary" :disabled="!selected.length" @click="begin(true)">{{goal.trim()||layout?'让助手生成方案':'进入工作台'}}</button>
      </div>
      <small>助手在本机运行，读取要求、表头、版式短标签和配置，不读取源表明细。</small>
    </fieldset>
  </section>
  <aside class="library">
    <h2>从示例开始</h2>
    <div class="featured">
      <small>真实版式 · 已配置规则</small>
      <button :disabled="locked" @click="emit('open','master')"><strong>企业往来询证函</strong><small>{{titles.master}}</small><span>→</span></button>
      <button class="link" :disabled="locked" @click="stageMaster">用这组文件重新生成方案</button>
    </div>
    <button v-for="(ex,key) in examples" v-show="key!=='master'" :key="key" :disabled="locked" @click="emit('open',key)">
      <strong>{{ex.title}}</strong><small>{{titles[key]}}</small><span>→</span>
    </button>
    <h2>我的模板</h2>
    <template v-if="saved.length">
      <div class="saved-item" v-for="(s,i) in saved" :key="s.id">
        <div><strong>{{s.name}}</strong><small>v{{s.revision}} · {{s.hasLayout?'自定义版式':'数据工作簿'}}</small></div>
        <button class="primary" :disabled="locked" @click="handoff.toRunner({code,id:s.id})">使用</button>
        <button class="link" :disabled="locked" @click="emit('open',String(i))">编辑</button>
      </div>
    </template>
    <p v-else>保存后的模板会出现在这里。下次替换数据文件，就能沿用加工步骤和版式。</p>
    <button class="link" :disabled="locked" @click="emit('open','blank')">＋ 手动创建空白模板</button>
  </aside>
</div>
</template>
<style scoped>
.start{display:grid;grid-template-columns:minmax(0,1fr) minmax(258px,30%);border-top:var(--edge)}
.intake{padding:clamp(24px,3.6vw,54px) clamp(24px,6.5vw,102px);min-width:0}
.intake h1{font-size:clamp(22px,2.15vw,32px);letter-spacing:-.025em;line-height:1.35;font-weight:650}
.intake>p,.library p{margin:10px 0;color:var(--secondary);line-height:1.8}
fieldset{padding:0;border:0;margin:24px 0 0;min-width:0}
.dropzone{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:7px;cursor:pointer;min-height:214px;border:1.5px dashed #90b9a6;background:#f6fbf8;border-radius:12px;text-align:center;box-shadow:0 2px 7px rgba(15,107,72,.04);transition:background .16s,border-color .16s,box-shadow .16s}
.dropzone.compact{min-height:55px}
.dropzone:hover,.dropzone.over,.dropzone:focus-within{background:#eef9f3;border-color:var(--green);box-shadow:0 4px 14px rgba(15,107,72,.09)}
.dropzone svg{margin-bottom:7px;transition:transform .18s}
.dropzone:hover svg,.dropzone.over svg{transform:translateY(-5px)}
.dropzone b{color:var(--green);font-size:15px}
.mapping{margin:18px 0 8px;max-height:375px;overflow:auto;padding-right:4px}
.mapping header,.options,.begin,.entry label{display:flex;align-items:center;gap:8px}
.mapping header{flex-wrap:wrap}
.mapping header b{margin-right:auto}
.mapping>small{display:block;margin:5px 0 10px}
.entry{display:grid;grid-template-columns:minmax(120px,1fr) 106px minmax(132px,.85fr) auto;gap:10px 14px;align-items:center;border:var(--edge);padding:12px;border-radius:9px;background:white;margin:8px 0;box-shadow:0 1px 3px rgba(16,32,25,.035)}
.entry:hover{border-color:var(--accent-border)}
.entry .fields{display:flex;gap:5px;flex-wrap:wrap}
.fields span{padding:2px 8px;background:#eef4f1;color:var(--secondary);border-radius:99px;font-size:11px}
.entry label{min-width:0;white-space:nowrap;font-size:12px;color:var(--secondary)}
.entry label span{white-space:normal;overflow-wrap:anywhere;color:var(--ink);font-size:13px;font-weight:550}
.entry label small{display:block;font-weight:400}
.entry>small{grid-column:1/-1;overflow-wrap:anywhere}
.panel .entry label input:not([type=checkbox]){width:100%;min-width:0;height:32px;color:var(--ink)}
.goal{display:grid;gap:8px;font-size:14px;font-weight:600;margin-top:24px}
textarea{min-width:0;font-weight:400;font-family:inherit;font-size:14px;line-height:1.7;resize:vertical;width:100%;border:1px solid var(--border-input);border-radius:8px;padding:12px 14px}
.options{margin:10px 0 20px;flex-wrap:wrap}
.layout-choice,.entry label:has(.sr-file){color:var(--green);cursor:pointer;font-weight:550;overflow-wrap:anywhere}
.layout-choice:focus-within{outline:2px solid var(--green)}
.begin{justify-content:flex-end;border-top:var(--edge);padding-top:18px;flex-wrap:wrap}
.begin button{padding:0 18px;height:39px}
fieldset>small{display:block;text-align:right;margin-top:12px}
.library{background:#f9fbfa;padding:clamp(24px,3.6vw,54px) clamp(18px,2.6vw,40px);border-left:var(--edge);overflow-wrap:anywhere;min-width:0;border-radius:0 0 12px}
.sample{margin-top:12px;padding:12px;background:var(--soft);font-size:13px;line-height:1.7;border-radius:8px}
.library h2{font-size:15px;margin-bottom:12px}
.library h2:not(:first-child){margin-top:32px}
.library button:not(.link,.primary){
  display:grid;grid-template-columns:minmax(0,1fr) auto;gap:4px 10px;width:100%;height:auto;
  text-align:left;white-space:normal;overflow-wrap:anywhere;background:transparent;border-radius:8px;
  border:none;padding:12px 10px;transition:background .16s,transform .16s
}
.library button:not(.link,.primary):hover{background:#ebf3ef}
.library button:hover strong,.library button:hover span{color:var(--green)}
.library button span{grid-area:1/2/3/3;align-self:center;color:#6c8177;font-size:18px;transition:transform .18s}
.library button:hover span{transform:translateX(3px)}
.library>.link{margin-top:12px}
.saved-item{display:flex;align-items:center;gap:6px;border-top:var(--edge);padding:11px 0}
.saved-item div{flex:1;min-width:0}
.saved-item small{display:block}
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
@media(max-width:1030px){
  .entry{grid-template-columns:minmax(0,1fr) 124px}
  .entry label:nth-child(3){grid-column:1}
  .entry button{justify-self:end}
  .intake{padding:24px}
}
@media(max-width:760px){
  .start{grid-template-columns:minmax(0,1fr)}
  .library{border:0;border-top:var(--edge)}
  .intake{padding:22px 16px}
  .dropzone{min-height:172px;padding:10px}
  .entry{grid-template-columns:minmax(0,1fr) 105px;gap:8px}
  .begin button{padding:0 9px}
}
</style>
