<script setup>
import {computed,ref,nextTick} from 'vue'
import {diffGroups,diffStatus} from './platform.js'
const modal=ref(),diff=ref(),name=ref('')
const groups=computed(()=>diff.value?diffGroups(diff.value):[])
async function open(title,data){
  name.value=title
  diff.value=data
  await nextTick()
  modal.value.showModal()
  modal.value.scrollTop=0
}
defineExpose({open})
</script>

<template>
  <dialog ref="modal" aria-labelledby="compare-title" class="comparison">
    <template v-if="diff">
      <header>
        <div><h2 id="compare-title">版本对比 <span>v{{diff.fromRevision}} → v{{diff.toRevision}}</span></h2>
          <p>{{name}}</p>
        </div>
        <button @click="modal.close()">关闭</button>
      </header>
      <div class="notes">
        <div><b>v{{diff.fromRevision}}</b>{{diff.fromChangeNote||'未填写变更说明'}}</div>
        <div><b>v{{diff.toRevision}}</b>{{diff.toChangeNote||'未填写变更说明'}}</div>
      </div>
      <div class="columns"><span>变更项</span><span>v{{diff.fromRevision}} · 变更前</span><span>v{{diff.toRevision}} · 变更后</span></div>
      <section v-for="group in groups" :key="group.title">
        <h3>{{group.title}} <small v-if="!group.items.length">未变更</small></h3>
        <div v-for="item in group.items" :key="item.key" class="change">
          <b :class="item.status">{{diffStatus[item.status]}}</b>
          <strong>{{item.key}}</strong>
          <template v-if="item.beforeSummary||item.afterSummary">
            <div class="prior"><small>v{{diff.fromRevision}}</small>{{item.beforeSummary||'—'}}</div>
            <div><small>v{{diff.toRevision}}</small>{{item.afterSummary||'—'}}</div>
          </template>
        </div>
      </section>
    </template>
  </dialog>
</template>

<style scoped>
.comparison{width:min(820px,calc(100% - 24px));max-height:88dvh;padding:0 24px 12px;border:var(--edge);border-radius:14px;
  box-shadow:0 16px 52px #10201925;color:inherit;overflow-wrap:anywhere;overscroll-behavior:contain}
.comparison::backdrop{background:#10201952}
header,h2,h3{display:flex;align-items:center;gap:12px}
header{position:sticky;top:0;z-index:1;background:white;padding:20px 0 14px;justify-content:space-between}
header button{flex:none;height:32px}
header p{margin-top:4px;color:var(--secondary)}
.comparison h2{font-size:18px;flex-wrap:wrap}
h2 span{color:var(--green);font-size:15px}
.notes,.change{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px 20px}
.notes{background:#f3f8f5;border-radius:8px;padding:12px 14px;margin-bottom:16px;color:var(--secondary)}
.notes b{color:var(--green);margin-right:8px}
.columns{display:grid;grid-template-columns:36px minmax(90px,0.6fr) repeat(2,minmax(0,1fr));gap:12px;padding-bottom:8px;color:var(--muted);font-size:12px}
.columns span:first-child{grid-column:span 2}
section{padding:12px 0;border-top:var(--edge)}
.comparison h3{margin:0;font-size:13px;justify-content:space-between}
small{font-weight:400;color:var(--muted)}
.change{grid-template-columns:36px minmax(90px,0.6fr) repeat(2,minmax(0,1fr));gap:12px;margin-top:9px;font-size:12px;align-items:baseline}
.change b{font-size:11px;border-radius:5px;padding:2px 6px;text-align:center;white-space:nowrap}
.change strong{font-weight:550}
.change small{display:none}
.ADDED{background:#e8f5ee;color:#0f6b48}
.MODIFIED{background:#fff3db;color:#895311}
.REMOVED{background:#ffede8;color:#a2452c}
.prior{color:var(--muted)}
@media(max-width:600px){
  .comparison{padding-inline:16px}
  .notes{grid-template-columns:1fr}
  .columns{display:none}
  .change{grid-template-columns:auto minmax(0,1fr);gap:6px 10px}
  .change div{grid-column:1/-1;display:grid;grid-template-columns:32px minmax(0,1fr)}
  .change small{display:block}
}
</style>
