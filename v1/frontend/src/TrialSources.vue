<script setup>
import {money} from './report.js'
defineProps({result:Object})
</script>
<template>
  <details class="sources">
    <summary>核对本函来源行（每份表最多显示 10 行）</summary>
    <div>
      <table>
        <caption>应收账款余额底稿 · 合并前</caption>
        <thead><tr><th>行号</th><th>合同号</th><th>合同金额</th><th>累计收款</th><th>应收余额</th><th>已开票金额</th><th>发货日期</th></tr></thead>
        <tbody><tr v-for="c in result.contracts" :key="c.row">
          <td>{{c.row}}</td><td>{{c.contract}}</td><td>{{money(c.amount)}}</td><td>{{money(c.received)}}</td>
          <td>{{money(c.balance)}}</td><td>{{money(c.invoiced)}}</td><td>{{c.shipDate||'—'}}</td>
        </tr></tbody>
      </table>
      <table v-if="result.postings.length">
        <caption>客户明细账 · 已匹配，整理前</caption>
        <thead><tr><th>行号</th><th>匹配合同</th><th>凭证日期</th><th>总账科目</th><th>凭证类型</th><th>原始金额</th><th>摘要</th></tr></thead>
        <tbody><tr v-for="l in result.postings" :key="l.row">
          <td>{{l.row}}</td><td>{{l.contract}}</td><td>{{l.date||'—'}}</td><td>{{l.account}}</td>
          <td>{{l.type||'—'}}</td><td>{{money(l.amount)}}</td><td>{{l.text||'—'}}</td>
        </tr></tbody>
      </table>
      <p v-else>没有匹配到流水。请检查纳入科目、客户编码和付款参考。</p>
    </div>
  </details>
</template>
<style scoped>
.sources{font-size:13px;margin:10px 0 16px}
.sources>div{overflow:auto}
table{width:100%;border-collapse:collapse;min-width:680px;font-variant-numeric:tabular-nums}
caption,td,th{text-align:left;padding:6px 10px;overflow-wrap:anywhere;max-width:200px}
caption{padding-top:12px;font-weight:600;color:#116443}
th{background:var(--bg-subtle)}
td{border-bottom:1px solid var(--border-default)}
</style>
