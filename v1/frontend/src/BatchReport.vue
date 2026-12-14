<script setup>
import { computed,ref } from 'vue'
import {money as amount,issuesFor,classification} from './report.js'

const props = defineProps({ batch: { type: Object, required: true } })
const report = computed(() => props.batch.report)
const letters = computed(() => report.value?.letters ?? [])
const issues = computed(() => report.value?.issues ?? [])
const blockedCount = computed(() => letters.value.filter(row => row.blocked).length)
const eligibleCount = computed(() => letters.value.filter(row => row.blocked === false).length)
const filter=ref(blockedCount.value?'阻断':'全部')
const rows=computed(()=>letters.value.map(l=>{let problems=issuesFor(l,issues.value);return {...l,problems,state:classification(l,problems)}}))
const issueRows=computed(()=>new Set(issues.value.map(i=>[i.source,i.sheet,i.row].join('|'))).size)
</script>

<template>
  <section class="panel" aria-label="批次校验报告">
    <div class="section-head">
      <div>
        <h2>{{ batch.status === 'GENERATED' ? '生成结果' : '预检结果' }}</h2>
        <p>批次 {{ batch.businessNo || '旧版记录' }} · {{ batch.subjectName }} · 方案版本 {{ batch.version }} · 截止日期 {{ batch.cutoff }}</p>
      </div>
      <slot name="actions" />
    </div>
    <template v-if="report">
      <dl class="metrics">
        <div><dt>可生成 / 全部</dt><dd>{{eligibleCount}} / {{letters.length}}</dd></div><div><dt>阻断函件</dt><dd :class="{bad:blockedCount}">{{blockedCount}}</dd></div><div><dt>异常行数</dt><dd>{{issueRows}}</dd></div><div><dt title="合同额 − 收款 − 底稿余额">勾稽差额</dt><dd :class="{bad:report.contractDifference && !/^0(?:\.0+)?$/.test(report.contractDifference)}">{{ amount(report.contractDifference) }}</dd></div>
        <div><dt title="仅汇总已知底稿余额">底稿余额合计</dt><dd>{{ amount(report.sourceTotal) }}</dd></div>
        <div><dt>可生成合计</dt><dd>{{ amount(report.eligibleTotal) }}</dd></div>
        <div><dt>阻断合计</dt><dd>{{ amount(report.blockedTotal) }}</dd></div>
      </dl>
      <h3>逐函结果 <small>可生成 {{ eligibleCount }} / 阻断 {{ blockedCount }}</small></h3>
      <nav class="tabbar"><button v-for="f in ['全部','阻断','告警','通过']" :key="f" :aria-pressed="filter===f" @click="filter=f">{{f}} ({{f==='全部'?rows.length:rows.filter(r=>r.state===f).length}})</button></nav>
      <el-table :data="rows.filter(r=>filter==='全部'||r.state===filter)" empty-text="没有逐函记录" max-height="460">
        <el-table-column type="expand"><template #default="{row}"><p v-if="!row.problems.length">此函未记录定位信息。</p><p v-for="(p,i) in row.problems" :key="i">{{p.sheet}} 第 {{p.row}} 行 · {{p.message}}</p></template></el-table-column>
        <el-table-column prop="group" label="底稿分组" min-width="100" />
        <el-table-column prop="customer" label="客户编码" min-width="120" />
        <el-table-column prop="name" label="客户名称" min-width="155" />
        <el-table-column label="合同数" width="70" align="right"><template #default="{row}">{{new Set(row.arLines.map(a=>a.contract).filter(Boolean)).size}}</template></el-table-column>
        <el-table-column label="已发货" min-width="110" align="right"><template #default="{row}">{{amount(row.shippedAmount)}}</template></el-table-column>
        <el-table-column label="未发货" min-width="110" align="right"><template #default="{row}">{{amount(row.unshippedAmount)}}</template></el-table-column>
        <el-table-column label="应收余额" min-width="125" align="right"><template #default="{ row }">{{ amount(row.balance) }}</template></el-table-column>
        <el-table-column prop="ledgerRows" label="明细行数" min-width="95" align="right" />
        <el-table-column label="明细净额" min-width="125" align="right"><template #default="{ row }">{{ amount(row.ledgerNet) }}</template></el-table-column>
        <el-table-column label="校验状态" min-width="105"><template #default="{ row }"><span class="status" :class="{pass:row.state==='通过',warn:row.state==='告警',blocked:row.state==='阻断'}">{{row.state}}</span></template></el-table-column>
      </el-table>
      <p class="hint">同函同合同合并后，有发货日期即计入已发货。明细行数为匹配的原流水笔数，明细净额独立核对。</p><p v-if="!issues.length" class="issue-empty">异常明细 (0) · 本批次未检出阻断或异常行</p><h3 v-else>异常明细 <small>{{ issues.length }} 条</small></h3>
      <el-table v-if="issues.length" :data="issues" empty-text="未记录异常" max-height="460">
        <el-table-column prop="rule" label="规则" min-width="140" />
        <el-table-column prop="source" label="来源" min-width="110" />
        <el-table-column prop="sheet" label="工作表" min-width="130" />
        <el-table-column prop="row" label="行号" min-width="65" />
        <el-table-column prop="message" label="说明" min-width="260" />
      </el-table>
    </template>
    <p v-else>服务尚未返回报告。</p>
  </section>
</template>
