<script setup>
import {computed} from 'vue'
import {tableLabel} from './ruleText.js'
import {checkDetails,checkGroups,needsTrialReview,referenceDiffers,referenceText,reviewFlagged,sourceName,trialMessage,trialNotes} from './trialReport.js'
const props=defineProps({report:Object,reference:Object,review:Object,sources:Array,sheets:Array,plan:Object})
const message=computed(()=>trialMessage(props.report,props.reference,props.review))
const attention=computed(()=>needsTrialReview(props.report,props.reference,props.review))
const notes=computed(()=>trialNotes(props.report))
const checks=computed(()=>checkGroups(props.report))
const compare=computed(()=>referenceDiffers(props.reference))
const explain=text=>referenceText(text,props.sources,props.sheets)
</script>
<template>
  <section class="audit" aria-label="试算核对">
    <header :class="{attention,ok:!attention&&report?.status==='CHECKED'&&checks.same.length}">
      <h3>{{message[0]}}</h3>
      <p>{{message[1]}}</p>
    </header>
    <template v-if="report">
      <div v-if="report.fileCount!=null" class="figures">
        <span><b>{{report.fileCount.toLocaleString()}}</b> 份文件</span>
        <span v-if="report.detailRows!=null"><b>{{report.detailRows.toLocaleString()}}</b> 行明细</span>
        <span v-if="report.subtotalRows"><b>{{report.subtotalRows.toLocaleString()}}</b> 行小计</span>
      </div>

      <div v-for="(c,i) in checks.different" :key="i" class="amount">
        <strong>{{c.label}}</strong>
        <p class="attention">{{checkDetails(c)}}</p>
        <dl><dt>对照合计</dt><dd>{{c.before}}</dd><dt>试算合计</dt><dd>{{c.after}}</dd></dl>
      </div>
      <ul v-if="notes.length" class="notes">
        <li v-for="([title,body],i) in notes" :key="i">
          <strong v-if="title">{{title}}</strong>
          <p>{{body}}</p>
        </li>
      </ul>

      <details v-if="report.details?.length||report.groupCount" :open="!!report.emptyDetailFiles">
        <summary>各表明细<span v-if="report.groupCount"> · {{report.groupCount}} 组</span></summary>
        <p v-if="!report.details?.length">本次没有逐行填充的明细。</p>
        <template v-else>
          <p class="muted">统计全部文件，明细行数不含小计。</p>
          <div v-for="(d,i) in report.details" :key="i" class="area">
            <div><strong>{{d.sheet}}</strong><span v-if="d.row"> · 第 {{d.row}} 行起</span></div>
            <span class="muted">取自 {{plan?tableLabel(d.input,plan):d.input}}</span>
            <p>{{d.rows.toLocaleString()}} 行明细<span v-if="d.subtotalRows"> · {{d.subtotalRows}} 行小计</span><span v-if="d.emptyFiles" class="attention"> · {{d.emptyFiles}} 份无明细</span></p>
          </div>
          <p v-if="report.emptyDetailFiles===0" class="muted">每份文件的明细区都有数据。</p>
          <p v-if="report.duplicateRows===0" class="muted">没有发现跨组重复的明细。</p>
        </template>
      </details>
      <details v-if="checks.same.length">
        <summary>已核对一致的汇总值 · {{checks.same.length}} 项</summary>
        <div v-for="(c,i) in checks.same" :key="i" class="amount">
          <strong>{{c.label}}</strong>
          <p>两边合计均为 {{c.after}}</p>
          <p class="muted">{{checkDetails(c)}}</p>
        </div>
      </details>
      <p v-else-if="attention&&report.fileCount!=null&&!checks.different.length" class="muted">没有可独立核对的汇总值，请在预览中检查。</p>
    </template>

    <details v-if="reference" class="reference" :open="compare">
      <summary>参考成品比对 · {{compare?'待核对':reference.compared&&reference.match?'核对范围内一致':'未完成'}}</summary>
      <p v-if="reference.fileNames?.checked">文件名一致 {{reference.fileNames.matched}} / {{reference.fileNames.checked}} 份</p>
      <p v-if="!reference.compared" class="muted">尚未完成试算结果与参考成品的比对。</p>
      <p v-else-if="reference.match&&!compare" class="ok">已核对的结构和数据一致。</p>
      <p v-else-if="!reference.differences?.length" class="attention">请对照成品检查文件名、工作表和填充内容。</p>
      <ul v-if="reference.differences?.length" class="notes">
        <li v-for="d in reference.differences" :key="d">{{explain(d)}}</li>
      </ul>
      <details v-if="reference.structure?.length">
        <summary>成品工作表 · {{reference.structure.length}} 张</summary>
        <p v-for="s in reference.structure" :key="s.sheet">{{sheets?.[s.sheet-1]||'第 '+s.sheet+' 张表'}} · {{s.files}} 份<span v-if="s.minRows!=null"> · 明细 {{s.minRows}}{{s.maxRows!==s.minRows?'–'+s.maxRows:''}} 行</span></p>
      </details>
      <details v-if="reference.naming||reference.pattern||reference.filenameStatus||reference.rules||reference.candidates?.length||reference.partial||reference.ambiguousProcesses">
        <summary>从成品推测的规则</summary>
        <p v-if="reference.naming">按 {{sourceName(reference.naming.from,sources)}} 的「{{reference.naming.by}}」分组，核对了 {{reference.naming.checkedFiles}} 份。</p>
        <p v-if="reference.pattern">文件名可能采用 {{reference.pattern}}</p>
        <p v-else-if="reference.filenameStatus" class="muted">无法确定唯一的命名规则。</p>
        <p v-if="reference.rules">发现 {{reference.rules}} 项可能的加工规则。</p>
        <p v-if="reference.partial||reference.ambiguousProcesses" class="muted">部分规则依据不足，已略过不能确定的推断。</p>
        <p class="candidate" v-for="(item,i) in reference.candidates" :key="i">{{explain(item)}}</p>
      </details>
    </details>
    <details v-if="review" class="review" :open="reviewFlagged(review)">
      <summary>助手复核 · {{review.incomplete?'未完成':review.issues?.length?review.issues.length+' 项待核对':'未发现明确冲突'}}</summary>
      <p v-if="review.model" class="muted">复核模型 · {{review.model}}</p>
      <p>{{review.message||'助手对照你的要求检查配置，金额以工作台试算为准。'}}</p>
      <ul class="notes" v-if="review.issues?.length">
        <li v-for="issue in review.issues" :key="issue">{{issue}}</li>
      </ul>
    </details>
  </section>
</template>
<style scoped>
.audit{font-size:13px;line-height:1.6;padding:2px 4px 12px;overflow-wrap:anywhere;font-variant-numeric:tabular-nums}
header{padding-bottom:10px}
h3{font-size:15px;margin:0 0 4px;font-weight:600}
header p,.muted,.area span,.candidate{font-size:12px;color:var(--secondary)}
.figures{display:flex;flex-wrap:wrap;align-items:baseline;gap:4px 15px;margin:0 0 12px;color:var(--secondary)}
.figures b{font-size:17px;font-weight:600;color:var(--ink)}
details{border-top:var(--edge);padding:10px 0}
details details{margin:6px 0 0 10px;padding:6px 0 0;font-size:12px;border-top:0}
summary{cursor:pointer;color:var(--green);font-weight:550}
summary:hover{text-decoration:underline;text-underline-offset:3px}
details[open]>summary{margin-bottom:5px}
details p+p{margin-top:4px}
.notes{margin:0 0 12px;padding-left:17px}
.notes li+li{margin-top:8px}
.notes li::marker,.attention,.area .attention{color:#905300}
.notes strong+p{font-size:12px;color:var(--secondary);margin-top:1px}
details .notes{margin:5px 0 0}
.area,.amount{padding:6px 0}
.area+.area,.amount+.amount,.candidate+.candidate{border-top:var(--edge)}
.candidate{padding:4px 0}
.amount dl{display:grid;grid-template-columns:auto minmax(0,1fr);gap:2px 10px}
.amount dt{color:var(--secondary)}
.amount dd{text-align:right}
.amount:last-of-type{margin-bottom:6px}
.ok{color:var(--green)}
</style>
