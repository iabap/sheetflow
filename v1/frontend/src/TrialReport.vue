<script setup>
import {computed} from 'vue'
const props=defineProps({report:Object,reference:Object,review:Object})
const figures=computed(()=>[
  ['文件',props.report?.fileCount,'份'],['分组',props.report?.groupCount||null,'组'],
  ['明细',props.report?.detailRows,'行'],['小计',props.report?.subtotalRows||null,'行'],
  ['空明细文件',props.report?.emptyDetailFiles,'份'],['跨组重复',props.report?.duplicateRows,'行'],
  ['回退分组',props.report?.fallbackGroups||null,'组'],['回退流水',props.report?.fallbackRows||null,'行']
].filter(([,v])=>v!=null))
const attention=computed(()=>['REVIEW','ERROR'].includes(props.report?.status)||props.report?.warnings?.length)
</script>
<template>
  <section class="audit" aria-label="业务验收">
    <div v-if="report">
      <h3 :class="{notice:attention}">{{report.status==='ERROR'?'试算未完成':attention?'有项目需要核对':'试算结果'}}</h3>
      <dl><div v-for="[name,value,unit] in figures" :key="name" :class="{notice:value>0&&['跨组重复','空明细文件','回退分组'].includes(name)}">
        <dt>{{name}}</dt><dd>{{value.toLocaleString()}} {{unit}}</dd>
      </div></dl>
      <details v-if="report.details?.length">
        <summary>各表明细 · 不含小计行</summary>
        <div v-for="(d,i) in report.details" :key="i" class="line">
          <span>{{d.sheet}} · {{d.input}}</span><b>{{d.rows}} 行<span v-if="d.emptyFiles" class="notice"> · {{d.emptyFiles}} 份空</span></b>
        </div>
      </details>
      <h4>金额与数值核对</h4>
      <p v-if="!report.checks?.length" class="muted">没有可独立核对的汇总值，请结合预览确认。</p>
      <div v-for="(c,i) in report.checks" :key="i" class="amount">
        <strong>{{c.label}}</strong>
        <p>核对依据 {{c.before}} · 试算值 {{c.after}}</p>
        <p :class="Number(c.difference)===0&&c.matchedGroups===c.totalGroups?'ok':'notice'">差额 {{c.difference}}<span v-if="c.totalGroups"> · {{c.matchedGroups}} / {{c.totalGroups}} 组一致</span></p>
      </div>
      <p v-for="w in report.warnings" :key="w" class="notice">{{w}}</p>
    </div>
    <p v-else class="muted">试算后可查看文件数量、明细行数和可核对的金额。</p>
    <div v-if="reference">
      <h4>参考成品比对</h4>
      <p v-if="reference.naming">分组依据 · {{reference.naming.from}} 的「{{reference.naming.by}}」，核对 {{reference.naming.checkedFiles}} 份</p>
      <p v-if="reference.pattern">推测命名规则 · {{reference.pattern}}</p>
      <p v-else-if="reference.filenameStatus" class="muted">没有足够证据确定唯一的命名规则。</p>
      <p v-if="reference.rules">发现 {{reference.rules}} 项可能的加工规则</p>
      <details v-if="reference.structure?.length">
        <summary>成品工作表 · {{reference.structure.length}} 张</summary>
        <p v-for="s in reference.structure" :key="s.sheet">第 {{s.sheet}} 张表 · {{s.files}} 份<span v-if="s.minRows!=null"> · 明细 {{s.minRows}}{{s.maxRows!==s.minRows?'–'+s.maxRows:''}} 行</span></p>
      </details>
      <details v-if="reference.candidates?.length">
        <summary>取值与加工依据 · 仅供核对</summary>
        <p class="muted">P 代表模板工作表，S 代表源表，数字按导入次序排列。</p>
        <p v-for="(item,i) in reference.candidates" :key="i">{{item}}</p>
      </details>
      <p v-if="reference.partial||reference.ambiguousProcesses" class="notice">部分规则依据不足，已略过不能确定的推断。</p>
      <p v-if="reference.fileNames?.checked">文件名一致 {{reference.fileNames.matched}} / {{reference.fileNames.checked}} 份</p>
      <p v-if="reference.compared" :class="reference.match?'ok':'notice'">{{reference.match?'已核对的结构和数据一致':'存在差异，请核对下方项目'}}</p>
      <p v-else class="muted">本次未完成成品比对。</p>
      <p v-for="d in reference.differences" :key="d" class="notice">{{d}}</p>
    </div>
    <div v-if="review">
      <h4>助手复核 · {{review.model}}</h4>
      <p class="muted">{{review.message||'基于规则和配置复核，金额以本地核对结果为准。'}}</p>
      <p class="notice" v-for="issue in review.issues" :key="issue">{{issue}}</p>
    </div>
  </section>
</template>
<style scoped>
.audit{font-size:13px;line-height:1.6;padding:2px 4px 12px;overflow-wrap:anywhere}
.audit h3,.audit h4{font-size:14px;margin:0 0 6px}
.audit h4{border-top:var(--edge);padding-top:12px;margin-top:14px}
.audit p{margin:4px 0}
.audit dl{display:grid;grid-template-columns:repeat(auto-fit,minmax(127px,1fr));gap:9px 18px;margin:10px 0 14px}
.audit dt,.muted{font-size:12px;color:var(--secondary)}
.audit dd{font-size:16px;font-weight:600;margin:0;font-variant-numeric:tabular-nums}
.audit summary{cursor:pointer;color:var(--green)}
.amount,.line{padding:6px 0;font-variant-numeric:tabular-nums}
.line{display:flex;justify-content:space-between;gap:8px}
.line b{flex:none}
.amount+.amount{border-top:var(--edge)}
.notice{color:#965300}
.ok{color:var(--green)}
</style>
