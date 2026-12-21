<script setup>
import {computed, nextTick, ref, shallowRef, watch} from 'vue'
import CellEditor from './CellEditor.vue'
import {templateRequest} from './templateProtocol.js'
import {textExtensions} from './workbookText.js'
const props = defineProps({profileId:[Number,String], file:File, published:Boolean,
  bindable:Boolean,bindings:Array,activeCell:Object,traces:Map,adapter:Object, result:Object, rows:Number, standard:Boolean, locked:Boolean, invalid:Boolean})
const emit = defineEmits(['pick','unauthorized','pending','apply','sheet'])
const markup = ref(props.invalid), index = ref(0), loading = ref(false), error = ref('')
const pages = shallowRef([]), selected = shallowRef(null)
const page = computed(() => pages.value[index.value])
const traced=computed(()=>props.traces?.get(page.value?.name))
const bound=computed(()=>new Map((props.bindings||[]).filter(b=>b.sheet===page.value?.name).map(b=>[b.cell,b.mode==='serial'?(b.field||'')+'{流水号}':b.field])))
// Keep the paper layout for templates and merged forms. Plain results can freeze their header.
const grid = computed(() => {
  const sheet=page.value, header=sheet?.lines[0]?.cells
  return props.result && !props.bindable && header?.length===sheet?.widths.length &&
    header?.every(c=>c.bold && c.across===1 && c.down===1) &&
    sheet.lines.every(line=>line.cells.length===header.length)
})
const widths=computed(()=>page.value.widths.map((n,i)=>{
  if(!grid.value)return Math.max(n,32)
  const longest=Math.max(...page.value.lines.map(line=>line.cells[i].text.length))
  return Math.max(n,112,Math.min(340,longest*13+24))
}))
const width = computed(() => widths.value.reduce((sum,n) => sum + n, 0))
const viewport=ref(null), canLeft=ref(false), canRight=ref(false)
function updateScroll(){
  const el=viewport.value
  canLeft.value=!!el && el.scrollLeft>1
  canRight.value=!!el && el.scrollLeft+el.clientWidth<el.scrollWidth-1
}
watch(viewport,(el,_,onCleanup)=>{
  updateScroll()
  if(!el)return
  const observer=new ResizeObserver(updateScroll)
  observer.observe(el)
  observer.observe(el.firstElementChild)
  onCleanup(()=>observer.disconnect())
},{flush:'post'})
function pan(direction){
  const el=viewport.value
  el.scrollBy({left:direction*el.clientWidth*.8,behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'auto':'smooth'})
}
const fields = computed(() => page.value?.lines.flatMap(row => row.cells).filter(marked) || [])
const editable=computed(()=>!!props.adapter?.editTemplate)
const changes=ref(new Map())
const key=c=>index.value+'!'+c.address
const change=c=>changes.value.get(key(c))
const extensions=computed(()=>grid.value ? new Map() : textExtensions(page.value.lines,widths.value,
  c=>bound.value.has(c.address)||traced.value?.has(c.address)||change(c)))
function displayedText(c){
  if(props.bindable && bound.value.has(c.address))return '〔'+bound.value.get(c.address)+'〕'
  return change(c)?.text ?? c.text
}
const firstChange=computed(()=>{
  const row=page.value?.lines.find(line=>line.cells.includes(selected.value))
  return row && change(row.cells[0])
})
function setChange(patch){
  const c=selected.value
  if(patch.text===c.text) delete patch.text
  if(patch.text===undefined && !patch.role) changes.value.delete(key(c))
  else changes.value.set(key(c),{...patch,sheet:page.value.name,address:c.address})
}
watch(()=>changes.value.size,n=>emit('pending',n>0),{flush:'sync'})
watch(()=>props.invalid,invalid=>{if(invalid) markup.value=true})
const lesson = computed(() => {
  const cell=selected.value
  if(!cell) return ''
  if(cell.note.includes('jx:area')) return '在 A1 插入普通批注，lastCell 指向工作表内容的右下角。'
  if(cell.note.includes('equipment')) return '同一函组内每份合同列一行。系统计算应收余额和未开票金额。'
  if(cell.note.includes('postings')) return '按合同列示流水、滚动余额和小计。只需设计一行，系统会自动分块。'
  if(cell.note.includes('jx:each')) return '只需设计一行，系统按明细条数重复这一行。lastCell 指向本行最后一列。'
  if(cell.text.includes('${customer.name}')) return '必填字段。生成时替换为收函客户名称，可以和固定文字写在一起。'
  if(cell.text.includes('${summary.totalBalance}')) return '必填字段。取当前函组的底稿余额合计，单独放在金额单元格中。'
  if(cell.text.startsWith('=')) return '汇总范围会随明细行展开。只支持本表 SUM 引用。'
  if(cell.text.includes('${c.')) return '同一合同的金额和收款分别相加，已开票金额取最大值。'
  if(cell.text.includes('${l.')) return '每份合同的流水按凭证日期排序，末尾自动插入小计。'
  return '保留花括号和字段名称，按需要修改前后的固定文字。'
})
function marked(cell) {
  return cell.note || cell.text.includes('${') || cell.text.startsWith('=')
}
function cellStyle(c) {
  const borders = [...'trbl'].map(side => c.borders.includes(side) ? '1px' : '0').join(' ')
  return {fontSize: Math.min(26,Math.max(12,c.size*1.25))+'px', fontWeight:c.bold?700:400,
    textAlign:c.align, borderWidth:borders,
    '--extra-width':extensions.value.has(c.address)?extensions.value.get(c.address)+'px':undefined}
}
watch([() => props.file, () => props.published], () => {
  if(!changes.value.size) index.value=0
  changes.value.clear()
})
watch(page, () => {selected.value = fields.value.find(c => c.note.includes('jx:each')) || fields.value[0] || page.value?.lines[0]?.cells[0]})
watch([()=>props.result, markup, () => props.file, () => props.published, () => markup.value ? 1 : props.rows], async (_,old,onCleanup) => {
  if(props.result){
    pages.value=props.result.sheets
    if(index.value>=pages.value.length)index.value=0
    return
  }
  let active = true
  onCleanup(() => {active=false})
  loading.value=true
  error.value=''
  pages.value=[]
  try {
    const body = templateRequest(props.profileId,props.file,props.rows)
    body.set('markup',String(markup.value))
    body.set('published',String(props.published))
    const result = await props.adapter.viewTemplate(body)
    if (active) pages.value = result.sheets
  } catch (e) {
    if (active) {
      error.value=e.message
      if(e.status===401) emit('unauthorized',e.message)
    }
  } finally { if(active) loading.value=false }
}, {immediate:true})
const bookElement=ref(null)
watch([()=>props.activeCell,pages],async ([target])=>{
  if(!target||(!props.bindable&&!props.traces))return
  const i=pages.value.findIndex(s=>s.name===target.sheet)
  if(i<0)return
  index.value=i
  await nextTick()
  bookElement.value?.querySelector('.viewport button[aria-pressed="true"]')?.scrollIntoView({block:'nearest',inline:'nearest'})
},{flush:'post',immediate:true})
function switchPage(i){
  if(i===index.value)return
  index.value=i
  emit('sheet',page.value.name)
}
</script>

<template>
<section ref="bookElement" class="book" aria-label="Excel 在线预览">
  <div class="book-bar">
    <div class="sheets" aria-label="工作表">
      <button type="button" v-for="(s,i) in pages" :key="s.name" :data-label="s.name" :aria-pressed="i===index" @click="switchPage(i)">{{s.name}}</button>
    </div>
    <div class="pan" v-if="page && (canLeft || canRight)">
      <span>共 {{page.widths.length}} 列</span>
      <button type="button" aria-label="向左查看列" :disabled="!canLeft" @click="pan(-1)">←</button>
      <button type="button" aria-label="向右查看列" :disabled="!canRight" @click="pan(1)">→</button>
    </div>
    <div v-if="!result" class="toggle">
      <button type="button" :disabled="invalid || !!changes.size" :aria-pressed="!markup" @click="markup=false">填充样张</button>
      <button type="button" :aria-pressed="markup" @click="markup=true">{{editable?'在线标注':'模板标注'}}</button>
    </div>
  </div>
  <div v-if="loading" role="status" class="status">正在读取工作表…</div>
  <div v-else-if="error" role="alert" class="status bad">{{error}}</div>
  <template v-else-if="page">
    <slot v-if="traced?.size" name="trace"/>
    <template v-if="markup && editable">
      <CellEditor v-if="selected" :key="key(selected)" :cell="selected" :sheet="page" :locked="locked" :change="change(selected)" :first-change="firstChange" @update="setChange"/>
      <div class="edit-bar">
        <span>{{changes.size?'已修改 '+changes.size+' 格，应用后可预览和发布。':'点击任意单元格即可编辑，蓝色表示已有标注。'}}</span>
        <button type="button" :disabled="locked || !changes.size" @click="changes.clear()">撤销修改</button>
        <button class="primary" type="button" :disabled="locked || !changes.size" @click="emit('apply',[...changes.values()])">应用标注</button>
      </div>
    </template>
    <div v-else-if="markup" class="inspector">
      <strong>{{selected?.address}}</strong>
      <div v-if="selected">
        <code v-if="selected.note">批注　{{selected.note}}</code>
        <code v-if="selected.text">内容　{{selected.text}}</code>
        <p>{{lesson}}</p>
      </div>
      <span v-else>本页没有动态字段</span>
      <small>选择蓝色单元格查看标注</small>
    </div>
    <div :key="page.name" ref="viewport" class="viewport" :class="{grid}" @scroll.passive="updateScroll" tabindex="0" :aria-label="page.name + ' 工作表'">
      <div class="paper" :style="{width:width+(grid?0:56)+'px'}">
        <table :aria-label="page.name">
          <colgroup><col v-for="(n,i) in widths" :key="i" :style="{width:100*n/width+'%'}"></colgroup>
          <tbody>
            <tr v-for="(line,i) in page.lines" :key="i" :style="{height:Math.min(200,line.height*1.28)+'px'}">
              <td v-for="c in line.cells" :key="c.address" :colspan="c.across" :rowspan="c.down" :style="cellStyle(c)"
                :class="{unwrapped:extensions.has(c.address)}" :title="extensions.has(c.address)?displayedText(c):undefined">
                <button type="button" v-if="traced?.has(c.address)" class="trace-value"
                  :aria-label="'追溯 '+page.name+' '+c.address+' '+c.text" :title="c.address+' '+c.text+' · 查看取值来源'"
                  :aria-pressed="activeCell?.sheet===page.name&&activeCell?.cell===c.address"
                  @click="emit('pick',{sheet:page.name,cell:c.address,text:c.text})"><span>{{c.text}}</span></button>
                <button type="button" v-else-if="bindable" :aria-label="page.name+' '+c.address"
                  :aria-pressed="activeCell?.sheet===page.name&&activeCell?.cell===c.address" :class="{plain:!bound.has(c.address)}"
                  :title="c.address+' '+displayedText(c)" @click="emit('pick',{sheet:page.name,cell:c.address})"><span>{{displayedText(c)}}</span></button>
                <button type="button" v-else-if="markup && (editable || marked(c))" :aria-label="c.address+' '+c.text" :aria-pressed="c===selected"
                  :class="{note:c.note,plain:!marked(c),changed:change(c)}" @click="selected=c"><span>{{displayedText(c)}}</span></button>
                <span v-else>{{c.text}}</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
    <p class="caption"><span>{{page.truncated?'仅显示前 100 行 · ':''}}{{bindable?'点击单元格标注':result?'工作簿预览':'内测样张'}} · 图片、分页和打印效果请在 Excel 中核对</span>
      <span v-if="standard">{{['有发货日期的合同计入已发货，负数保留原符号。','同合同合并列示，未开票金额为合同总价减累计开票。','按合同滚算余额，往来净额独立于函面合计。'][index]}}</span>
    </p>
  </template>
</section>
</template>
<style scoped>
.book{border:1px solid #dce4e0;border-radius:10px;overflow:hidden;min-width:0;box-shadow:0 1px 3px rgba(16,32,25,.04)}
.book-bar,.sheets,.toggle,.caption,.inspector{display:flex;align-items:center;gap:6px;flex-wrap:wrap}
.book-bar,.caption{justify-content:space-between;padding:8px 12px}
.book-bar{border-bottom:1px solid #e4ebe7;background:#fbfdfc}
.sheets{min-width:0}
.sheets button,.toggle button{border:0;min-height:30px;height:auto;padding:4px 12px;overflow-wrap:anywhere;background:transparent;font-size:13px;color:var(--secondary);white-space:normal}
.sheets button{display:inline-flex;flex-direction:column;align-items:center;justify-content:center;border-radius:99px;transition:background-color .14s,color .14s}
.sheets button::after{content:attr(data-label);font-weight:600;height:0;overflow:hidden;visibility:hidden;pointer-events:none;user-select:none}
.sheets button:hover{background:#edf3ef;color:var(--green)}
.sheets button[aria-pressed=true]{background:var(--soft);color:var(--green);font-weight:600;box-shadow:inset 0 0 0 1px #b8dcc9}
.toggle{background:var(--bg-subtle);padding:3px;border-radius:7px;gap:0}
.toggle button[aria-pressed=true]{background:white;color:var(--ink);box-shadow:0 1px 3px #0002}
.viewport,.status{background:#eaeeec;padding:20px;overflow:auto}
.viewport{max-height:clamp(500px,calc(100vh - 250px),800px);min-height:440px;scrollbar-width:thin;scrollbar-color:#bfcdc6 transparent}
.status{min-height:165px;text-align:center;padding-top:64px}
.paper{margin:auto;background:white;padding:22px 28px 32px;box-shadow:0 4px 20px rgba(16,32,25,.08),0 1px 3px rgba(16,32,25,.05);border-radius:2px}
.pan{display:flex;align-items:center;gap:5px;margin-left:auto;color:var(--secondary);font-size:12px}
.pan span{margin-right:5px}
.pan button{height:28px;width:32px;padding:0;font-size:16px;color:var(--green)}
.pan button:disabled{opacity:.45;cursor:default}
.viewport.grid{padding:0;background:#fff;scroll-padding-top:40px}
.grid .paper{min-width:100%;padding:0;box-shadow:none}
.grid table{font-family:inherit;color:var(--ink)}
.grid td{padding:7px 10px;box-shadow:inset -1px -1px #e3ebe7;font-variant-numeric:tabular-nums}
.grid tr:hover td{background:#f6faf8}
.grid tr:first-child td{position:sticky;top:0;z-index:2;background:#edf5f1;color:#234838;box-shadow:inset -1px -1px #cfdfd7}
table{width:100%;table-layout:fixed;border-collapse:collapse;color:#181818;font:14px/1.5 'Songti SC',SimSun,serif}
td{border:solid #444;padding:1px 4px;white-space:pre-wrap;overflow-wrap:anywhere;vertical-align:middle}
td button{height:auto;min-height:20px;width:100%;text-align:inherit;font:inherit;color:#174bb3;background:#eef5ff;border:0;border-radius:2px;padding:1px 3px;overflow-wrap:anywhere;white-space:pre-wrap;position:relative}
td button.note:after{content:'';position:absolute;right:0;top:0;border:4px solid transparent;border-top-color:#c26909;border-right-color:#c26909}
td button[aria-pressed=true]{outline:2px solid #2366cb}
.inspector{border-top:1px solid var(--border-default);padding:9px 14px;gap:16px;font-size:12px}
.inspector>div{min-width:0;flex:1}.inspector p{margin-top:3px}.inspector small{margin-left:auto}
.inspector code{display:block;overflow-wrap:anywhere;user-select:all}
.edit-bar{display:flex;gap:8px;align-items:center;flex-wrap:wrap;padding:0 14px 10px}
.edit-bar span{margin-right:auto;color:var(--secondary);font-size:12px}
.edit-bar button{height:30px}
td button.plain{background:transparent;color:inherit}
td button.changed{background:#fff0c4;color:#7b4400}
td button:hover,td button.plain:hover{background:#dfeaff}
td button:has(>span:empty){min-height:22px}
/* Only the text crosses empty columns. Each cell keeps its own hit target. */
td.unwrapped span{display:block;position:relative;z-index:1;width:calc(100% + var(--extra-width));white-space:pre;overflow:hidden;text-overflow:ellipsis}
td.unwrapped button{overflow:visible}
td.unwrapped button span{pointer-events:none}
td button.trace-value{padding:0;color:inherit;background:#eff9f3;box-shadow:inset 0 -1px #8abca1}
td button.trace-value:hover,td button.trace-value[aria-pressed=true]{color:#095f3d;background:#dcf5e6;outline:2px solid var(--green);z-index:1}
.inspector strong{color:#1849a0}
.caption{background:#fafcfb;border-top:1px solid #e6ece9;font-size:12px;color:var(--muted)}
@media(max-width:720px){.viewport{padding:10px}.book-bar{padding:6px}.sheets{gap:1px}}
</style>
