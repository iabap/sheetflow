<script setup>
import {computed} from 'vue'
import {titleFor} from './assistantReview.js'
const props=defineProps({value:Object,title:String})
const changed=computed(()=>[...props.value.metrics,...props.value.amounts].filter(m=>m.before!==m.after))
</script>
<template>
  <div class="impact" aria-label="修改影响">
    <strong v-if="title">{{title}}</strong>
    <div v-if="value.naming">分组、加工步骤、输出表和单元格标注均未改变</div>
    <template v-else>
      <span v-for="t in value.totals" :key="t.title">{{t.title}} {{t.count}} 项　</span>
      <details v-if="value.changes.length">
        <summary>查看 {{value.changes.length}} 项变动</summary>
        <div v-for="(c,i) in value.changes" :key="i">{{c.action}}{{titleFor(c)}}</div>
      </details>
    </template>
    <div class="compared" v-if="value.hasBaseline">
      <div v-if="value.renamed||value.added||value.removed">改名 {{value.renamed}} 份 · 新增 {{value.added}} 份 · 移除 {{value.removed}} 份</div>
      <div v-for="m in changed" :key="m.title">{{m.title}}　{{m.before}} → {{m.after}}</div>
      <div v-if="!changed.length&&value.metrics.length">{{value.metrics.map(m=>m.title).join('、')}}{{value.amounts.length?'及已核对的汇总值':''}}不变</div>
    </div>
    <div v-else>当前草稿没有可对照的试算结果</div>
    <div class="example" v-for="f in value.examples" :key="f.key"><span v-if="f.old">{{f.old}} → </span>{{f.name}}</div>
  </div>
</template>
<style scoped>
.impact{font-size:12px;line-height:1.65;padding:9px 0;border-top:var(--edge);overflow-wrap:anywhere}
.impact strong{display:block;font-size:13px}
.impact summary,.example{color:var(--green)}
.compared,.example{font-variant-numeric:tabular-nums;margin-top:4px}
.example span{color:var(--secondary)}
</style>
