<script setup>
import {downloadFile as download} from './flowDrafts.js'
import {computed} from 'vue'
import {functions,operations} from './flow.js'
const props=defineProps({section:String,item:Object,tables:Array,fields:Object,files:Array})
const emit=defineEmits(['rename','files','remove-file','op'])
const left=computed(()=>props.fields[props.item.input]||[])
const right=computed(()=>props.fields[props.item.right]||[])
const keyLabel=computed(()=>({ffill:'填充列',pivot:'行分组列',unpivot:'标识列',dedup:'去重依据'})[props.item.op]||'分组列')
const keyLimit=computed(()=>({ffill:64,pivot:8,unpivot:16})[props.item.op])
const keyOptions=computed(()=>left.value.filter(f=>!props.item.keys?.includes(f)&&
  !(props.item.op==='pivot'&&props.item.field===f)&&!(props.item.op==='unpivot'&&props.item.match?.includes(f))))
function addField(list,event){
  if(event.target.value)props.item[list]=[...(props.item[list]||[]),event.target.value]
  event.target.value=''
}
const ledgerKeys=['流水客户代码','合同号或付款参考','总账科目','凭证类型','凭证编号','凭证日期','反记账标志（X）']
const workpaperKeys=['底稿客户代码','底稿合同号','分组列（如询证函编号）']
const methods=computed(()=>props.item.op==='calc'?['add','sub','mul','div','coalesce','concat']:['eq','ne','gt','gte','lt','lte','contains','in','notIn','empty','notEmpty'])
const cols=computed(()=>props.section==='outputs'?props.item.columns:props.item.metrics)
function move(list,i,d){
  if(i+d<0 || i+d>=list.length)return
  list.splice(i+d,0,list.splice(i,1)[0])
}
function addCol(){
  const list=cols.value
  const field=left.value.find(f=>!list.some(c=>c.field===f))||''
  list.push(props.item.op==='group'?{field,fn:'sum',as:field+'合计'}:{field,as:''})
}
</script>
<template>
<div class="editor">
  <div class="grid">
    <label v-if="section==='outputs'">工作表名称<input v-model="item.sheet" maxlength="31"></label>
    <label v-else>{{section==='steps'?'步骤名称':'数据源名称'}}<input :value="item.name" maxlength="80" @change="emit('rename',$event.target.value.trim());$event.target.value=item.name"></label>
    <template v-if="section==='sources'">
      <label>工作表名称<input v-model="item.sheet" placeholder="留空取第一张表"></label>
      <label>表头行号<input v-model.number="item.header" type="number" min="1" max="100"></label>
    </template>
    <template v-else>
      <label v-if="section==='steps'">操作<select :value="item.op" @change="emit('op',$event.target.value)"><option v-for="(label,key) in operations" :value="key" :key="key">{{label}}</option></select></label>
      <label>{{item.op==='reconcile'?'流水表':item.op==='join'?'左表':'输入表'}}<select v-model="item.input"><option v-for="t in tables" :key="t">{{t}}</option></select></label>
      <label v-if="['join','append','reconcile'].includes(item.op)">{{item.op==='reconcile'?'底稿或合同汇总表':'右表'}}<select v-model="item.right"><option v-for="t in tables" :key="t" :disabled="item.op==='reconcile'&&t===item.input">{{t}}</option></select></label>
    </template>
  </div>
  <template v-if="section==='sources'">
    <label class="source-drop" @dragover.prevent @drop.prevent="emit('files',[...$event.dataTransfer.files])">
      <input type="file" class="sr-file" multiple accept=".xlsx,.xls,.csv" :aria-label="'为'+item.name+'选择文件'" @change="emit('files',[...$event.target.files]);$event.target.value=''">
      选择或拖入 Excel 文件
      <small>每份 ≤ 50 MB · 合计 ≤ 100 MB · 支持 .xlsx / .xls / .csv</small>
    </label>
    <div v-for="(file,i) in files" :key="i" class="line">
      <button class="link" :title="'下载 '+file.name" @click="download(file)">{{file.name}} ↓</button>
      <button class="link" @click="emit('remove-file',i)">移除</button>
    </div>
  </template>
  <template v-if="item.op==='join'">
    <div v-for="(_,i) in item.keys" :key="i" class="line">
      <input v-model="item.keys[i]" list="left-fields" placeholder="左表字段" aria-label="左表字段">
      <span>对应</span>
      <input v-model="item.match[i]" list="right-fields" placeholder="右表字段" aria-label="右表字段">
      <button class="link" @click="item.keys.splice(i,1);item.match.splice(i,1)">移除</button>
    </div>
    <button class="link" @click="item.keys.push('');item.match.push('')">＋ 添加关联条件</button>
    <div class="line"><label>匹配方式 <select :value="item.fn||'oneToOne'" @change="item.fn=$event.target.value">
      <option v-for="k in ['oneToOne','oneToMany','manyToOne','manyToMany']" :key="k" :value="k">{{functions[k]}}</option>
    </select></label></div>
    <p>保留全部左表记录。{{item.fn==='manyToMany'?'同一编号左边 2 行、右边 3 行会生成 6 行，金额可能重复。':item.fn==='oneToMany'?'一条主记录可匹配多条明细，主记录金额将重复出现。':item.fn==='manyToOne'?'多条明细可匹配同一条主记录，右表金额将重复出现。':'同一编号只匹配一次，重复时停止试算。'}}</p>
  </template>
  <p v-if="item.op==='append'">两张表按列名对齐，保留全部行。需要统一列名时，先添加「选列与改名」。</p>
  <div class="grid second" v-if="item.op==='sort'">
    <label>排序列<input list="left-fields" v-model="item.field"></label>
    <label>排序方式<select v-model="item.fn"><option v-for="f in ['numDesc','numAsc','asc','desc']" :key="f" :value="f">{{functions[f]}}</option></select></label>
  </div>
  <div v-if="item.op==='ledger'" class="grid second">
    <label>借贷方式<select :value="item.fn==='columns'?'columns':'signed'" @change="item.fn=$event.target.value;item.match=item.fn==='columns'?['']:[]"><option value="signed">按金额正负</option><option value="columns">独立借贷列（保留红冲）</option></select></label>
    <label>{{item.fn==='columns'?'借方金额列':'带正负号的金额列'}}<input list="left-fields" v-model="item.field"></label>
    <label v-if="item.fn==='columns'">贷方金额列<input list="left-fields" :value="item.match?.[0]" @input="item.match=[$event.target.value]"></label>
    <label>小计后缀<input v-model="item.as" placeholder="例如 合同应收小计"></label>
    <label>摘要列<input list="left-fields" v-model="item.arg"></label>
  </div>
  <p v-if="item.op==='ledger'">按上一张表的顺序累计，{{item.fn==='columns'?'按借方减贷方，空白按零处理，保留原列负数。':'正数记借方、负数记贷方。'}}小计显示在每组末尾，请用原始金额核对净额。</p>
  <template v-if="item.op==='reconcile'">
    <p v-if="!item.right||item.input===item.right" class="caution">请选择两张不同的表，一张提供流水，另一张提供合同和分组。</p>
    <h3>清理流水</h3>
    <p>按客户清理抵消项，保留净额。本步不限制科目和截止日期。如需限定范围，先添加「筛选行」，再选用筛选后的流水表。</p>
    <div class="grid second">
      <label v-for="(label,i) in ledgerKeys" :key="label">{{label}}<input v-model="item.keys[i]" list="left-fields"></label>
      <label>带正负号的金额列<input v-model="item.field" list="left-fields"></label>
      <label>摘要列<input v-model="item.arg" list="left-fields"></label>
    </div>
    <details class="cleanup">
      <summary>查看清理条件</summary>
      <ul>
        <li>同一客户的 SA 重分类合计为零时剔除。</li>
        <li>同日同号凭证合计为零，且全部是 AB、DA、DZ 清账记录，或有多行且摘要全空时，整组剔除。</li>
        <li>同一合同、同一天、不同凭证号，金额等额反向且至少一笔标有 X 时，成对剔除。</li>
        <li>剔除合计为零的提前开票税金调整。税金换算后的差额与调整额一致时，还原开票金额和摘要。</li>
      </ul>
    </details>
    <h3>按底稿分配流水</h3>
    <p>客户代码和合同号都匹配才归入对应分组。流水合同号为空时，尝试从摘要中识别唯一的底稿合同号。同一客户的同一合同只能对应一个分组。</p>
    <div class="grid second">
      <label v-for="(label,i) in workpaperKeys" :key="label">{{label}}<input v-model="item.match[i]" list="right-fields"></label>
      <label>新增归属列名<input v-model="item.as" maxlength="80" placeholder="归属分组"></label>
    </div>
    <div class="grid second">
      <label>整组没有匹配流水时<select v-model="item.fn">
        <option value="matched">不为该组添加流水</option>
        <option value="fallback">保留该组客户的全部有效流水</option>
      </select></label>
    </div>
    <p v-if="item.fn==='fallback'" class="caution" role="status">只要组内有一笔匹配，就只保留匹配的流水。同一客户涉及多个分组时，流水可能跨组重复，请勿直接跨组汇总金额。</p>
  </template>
  <template v-if="item.op==='formula'">
    <div class="grid second"><label>新列名<input v-model="item.as"></label>
      <label>插入字段<select value="" @change="if($event.target.value)item.arg+='['+$event.target.value+']';$event.target.value=''"><option value="">选择列…</option><option v-for="field in left" :key="field">{{field}}</option></select></label>
    </div>
    <label>本行 Excel 公式<input v-model="item.arg" style="width:100%" maxlength="2048" placeholder="=ROUND([单价]*[数量],2)"></label>
    <p>用 [列名] 引用当前行。可组合 IF、ROUND、MAX 等本地函数，试算后查看每一行的结果。</p>
  </template>
  <template v-if="item.op==='subtotal'">
    <p>从外到内选择分组列，例如客户 → 合同。每层小计只累计原始明细。总计请取上游表。</p>
    <div class="line"><label>小计文字写入 <input v-model="item.field" list="left-fields" placeholder="例如摘要"></label></div>
    <div class="line"><span>求和列</span><button class="column-chip" v-for="(field,i) in item.match" :key="field" @click="item.match.splice(i,1)">{{field}} ×</button>
      <select aria-label="添加求和列" value="" @change="if($event.target.value)item.match.push($event.target.value);$event.target.value=''">
        <option value="">添加求和列…</option><option v-for="field in left.filter(f=>!item.match.includes(f))" :key="field">{{field}}</option>
      </select></div>
  </template>
  <template v-if="['ledger','group','dedup','subtotal','ffill','pivot','unpivot'].includes(item.op)">
    <div class="line">
      <span>{{keyLabel}}</span>
      <button class="column-chip" v-for="(field,i) in item.keys" :key="i" @click="item.keys.splice(i,1)">{{field}} ×</button>
      <select :aria-label="'添加'+keyLabel" value="" :disabled="item.keys?.length>=keyLimit" @change="addField('keys',$event)">
        <option value="">添加{{keyLabel}}…</option>
        <option v-for="field in keyOptions" :key="field">{{field}}</option>
      </select>
      <select v-if="item.op==='dedup'" aria-label="重复时保留" v-model="item.fn"><option value="first">保留首行</option><option value="last">保留末行</option></select>
      <small v-else-if="!item.keys?.length">{{item.op==='group'?'当前汇总全表':item.op==='unpivot'?'可选，标识列会保留在每一行':'请选择'+keyLabel}}</small>
    </div>
  </template>
  <template v-if="item.op==='ffill'">
    <div class="line"><span>重置依据</span>
      <select aria-label="重置依据" :value="item.field||''" @change="item.field=$event.target.value">
        <option value="">连续填充，不重置</option><option v-for="field in left" :key="field">{{field}}</option>
      </select>
    </div>
    <p>用上方最近的非空值填补空白。重置列出现不同的非空值时，从该行重新开始。</p>
  </template>
  <template v-if="item.op==='pivot'">
    <div class="grid second">
      <label>透视列<select v-model="item.field"><option value="">请选择…</option>
        <option v-for="field in left.filter(f=>!item.keys?.includes(f))" :key="field">{{field}}</option>
      </select></label>
      <label>汇总方式<select v-model="item.fn"><option v-for="fn in ['sum','count','avg','max','min','first']" :key="fn" :value="fn">{{functions[fn]}}</option></select></label>
      <label v-if="item.fn!=='count'">取值列<select v-model="item.arg"><option value="">请选择…</option><option v-for="field in left" :key="field">{{field}}</option></select></label>
      <label>列名前缀<input v-model.trim="item.as" placeholder="可选，例如 销售额" maxlength="78"></label>
    </div>
    <p>透视列的每个非空值生成一列，最多 64 列。试跑后可查看实际列名。</p>
  </template>
  <template v-if="item.op==='unpivot'">
    <div class="line"><span>展开列</span>
      <button class="column-chip" v-for="(field,i) in item.match" :key="field" @click="item.match.splice(i,1)">{{field}} ×</button>
      <select aria-label="添加展开列" value="" :disabled="item.match?.length>=64" @change="addField('match',$event)">
        <option value="">添加展开列…</option><option v-for="field in keyOptions" :key="field">{{field}}</option>
      </select>
    </div>
    <div class="grid second">
      <label>原列名存为<input v-model.trim="item.field" maxlength="80" placeholder="项目"></label>
      <label>单元格值存为<input v-model.trim="item.as" maxlength="80" placeholder="数值"></label>
      <label>空白处理<select :value="item.fn||'nonEmpty'" @change="item.fn=$event.target.value"><option v-for="fn in ['nonEmpty','all']" :key="fn" :value="fn">{{functions[fn]}}</option></select></label>
    </div>
  </template>
  <template v-if="cols">
    <div v-for="(c,i) in cols" :key="i" class="line">
      <input v-if="c.fn!=='count'" list="left-fields" v-model="c.field" aria-label="来源列" placeholder="来源列">
      <select v-if="item.op==='group'" v-model="c.fn" aria-label="汇总方式"><option v-for="f in ['sum','max','min','avg','count','first']" :value="f" :key="f">{{functions[f]}}</option></select>
      <span>→</span>
      <input v-model="c.as" placeholder="输出列名" aria-label="输出列名">
      <button v-if="i" class="link" @click="move(cols,i,-1)">上移</button>
      <button class="link" @click="cols.splice(i,1)">移除</button>
    </div>
    <button class="link" @click="addCol">＋ {{item.op==='group'?'添加汇总指标':'选择输出列'}}</button>
    <small v-if="item.op!=='group'">未指定时保留全部列。可调整顺序、改名。</small>
  </template>
  <div class="grid second" v-if="['calc','if','filter'].includes(item.op)">
    <label>来源列<input list="left-fields" v-model="item.field"></label>
    <label>运算方式<select v-model="item.fn"><option v-for="f in methods" :value="f" :key="f">{{functions[f]}}</option></select></label>
    <template v-if="!['empty','notEmpty'].includes(item.fn)">
      <label>比较或计算对象<select v-model="item.constant"><option :value="false">另一列</option><option :value="true">固定值</option></select></label>
      <label>{{item.constant?'固定值':'另一列'}}<input :list="item.constant?undefined:'left-fields'" v-model="item.arg"></label>
    </template>
    <template v-if="item.op==='if'"><label>满足时填入<input v-model="item.yes"></label><label>否则填入<input v-model="item.no"></label></template>
    <label v-if="item.op!=='filter'">新增列名<input v-model="item.as"></label>
    <small v-if="['in','notIn'].includes(item.fn)">多个值用中文或英文逗号分隔。</small>
    <small v-if="item.fn==='div'">除法四舍五入保留 6 位小数。</small>
  </div>
  <datalist id="left-fields"><option v-for="f in left" :key="f" :value="f"/></datalist>
  <datalist id="right-fields"><option v-for="f in right" :key="f" :value="f"/></datalist>
</div>
</template>
<style scoped>
.editor{background:#fafcfb;border:1px solid #e4ebe7;border-radius:10px;padding:16px 18px;overflow-wrap:anywhere}
.editor label,.editor .line>span{font-size:12px;font-weight:550;color:var(--secondary);max-width:100%}
.editor button.column-chip{height:auto;min-height:28px;padding:3px 10px;font-size:12px;color:var(--green);background:var(--soft);border-color:var(--accent-border);border-radius:99px;white-space:normal;overflow-wrap:anywhere}
.editor button.column-chip:hover{background:#dbf0e4;border-color:#8abca4}
.editor .line button.link{max-width:100%;white-space:normal;overflow-wrap:anywhere}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(152px,100%),1fr));gap:10px}
.grid label{display:grid;gap:5px;min-width:0;font-size:12px;color:var(--secondary)}
.editor input,.editor select{min-width:0;width:100%;height:32px;font-weight:400;font-size:13px;color:var(--ink)}
.line,.second,.editor p{margin-top:12px}
.line{display:flex;gap:8px;flex-wrap:wrap;align-items:center}
.line>input,.line>select{flex:1;max-width:100%;min-width:min(100%,100px)}
.line span{overflow-wrap:anywhere}
.editor p{color:var(--secondary);font-size:12px}
.editor h3+p{margin-top:4px}
.cleanup{font-size:12px;color:var(--secondary)}
.cleanup summary{color:var(--green)}
.cleanup ul{margin:6px 0;padding-left:18px}
.editor p.caution{color:#91470b;background:#fff7e9;border-radius:6px;padding:8px 10px}
.source-drop{display:grid;text-align:center;gap:4px;margin-top:14px;cursor:pointer;background:var(--bg-canvas);padding:14px;border:1px dashed var(--border-input);border-radius:6px}
.source-drop:focus-within,.source-drop:hover{border-color:var(--green);background:var(--soft)}
@media(max-width:720px){.editor{padding:12px}}
</style>
