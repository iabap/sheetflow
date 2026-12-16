<script setup>
defineProps({items:Array})
</script>

<template>
  <section class="decision-history" aria-label="已提交的回答">
    <header>已提交的回答 · {{items.length}} 项</header>
    <article v-for="(item,index) in items" :key="index" class="decision-card">
      <div class="decision-question"><span class="question-index">{{index+1}}</span><b>{{item.question}}</b></div>
      <div class="decision-answer">
        <ul v-if="item.selected.length">
          <li v-for="answer in item.selected" :key="answer">
            <svg viewBox="0 0 16 16" aria-hidden="true"><path d="M3 8.5 6.2 12 13 4.5"/></svg>
            <span>{{answer}}</span>
          </li>
        </ul>
        <p v-if="item.custom"><strong v-if="item.selected.length">补充</strong>{{item.custom}}</p>
      </div>
      <details class="other-options" v-if="item.others.length">
        <summary>其他选项 · {{item.others.length}}</summary>
        <ul><li v-for="(option,i) in item.others" :key="i">{{option}}</li></ul>
      </details>
    </article>
  </section>
</template>

<style scoped>
.decision-history{display:grid;grid-template-columns:minmax(0,1fr);gap:9px;margin:2px 0 12px;overflow-wrap:anywhere;line-height:1.55;font-size:13px}
header{font-size:12px;font-weight:550;color:var(--secondary)}
.decision-card{border:1px solid #d8e4dd;border-radius:11px;background:white;min-width:0;padding:12px}
.decision-question{display:flex;align-items:flex-start;gap:8px}
.decision-question b{min-width:0;font-weight:600;white-space:pre-wrap}
.question-index{flex:none;display:grid;place-items:center;border-radius:6px;background:var(--soft);color:var(--green);width:21px;height:21px;font-size:12px;font-weight:600}
.decision-answer{border-radius:7px;background:#edf8f1;color:#105e40;margin-top:10px;font-size:13px;white-space:pre-wrap}
ul{list-style:none;margin:0;padding:0}
.decision-answer li,.decision-answer p{display:flex;align-items:flex-start;gap:7px;margin:0;padding:8px 10px}
.decision-answer li+li,.decision-answer ul+p{border-top:1px solid #d6ebde}
.decision-answer strong{flex:none;font-size:12px;font-weight:600}
svg{flex:none;width:15px;height:15px;stroke:currentColor;fill:none;stroke-width:1.9;stroke-linejoin:round;stroke-linecap:round;margin-top:2px}
.other-options{font-size:12px;color:var(--secondary);margin-top:8px}
.other-options summary{cursor:pointer;display:inline-flex;gap:7px;align-items:center;min-height:21px;list-style:none}
.other-options summary::-webkit-details-marker{display:none}
.other-options summary:after{content:'';width:5px;height:5px;border-right:1.5px solid currentColor;border-bottom:1.5px solid currentColor;transform:rotate(45deg);margin-top:-3px}
.other-options[open] summary:after{transform:rotate(225deg);margin-top:3px}
.other-options summary:hover{color:var(--green)}
.other-options li{padding:8px 4px;border-top:var(--edge);white-space:pre-wrap}
.other-options ul{margin-top:5px}
.other-options li:last-child{padding-bottom:0}
</style>
