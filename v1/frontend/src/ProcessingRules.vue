<script setup>
import {header} from './processing.js'
const props=defineProps({columns:Object,rules:Object})
const col=key=>header(props.columns,key)
defineEmits(['trial'])
</script>

<template>
  <section class="rules">
    <div class="intro">
      <div>
        <h2>两份源表如何生成一封函</h2>
        <p>下方位置以标准模板为例。改过模板后，可在「在线标注」点选任意字段查看实际来源。</p>
      </div>
      <button type="button" @click="$emit('trial')">去试算</button>
    </div>

    <section>
      <h3>底稿 → 询证函、设备报表</h3>
      <p>按「{{col('ar.group')}}」分函，每封函只允许一个客户。函内按「{{col('ar.contract')}}」合并，保留合同首次出现的顺序。</p>
      <div class="control-row">
        <label>同合同的开票金额
          <select v-model="rules.sumInvoices" aria-label="同合同的开票金额">
            <option :value="false">取最大值（每行填合同累计数）</option>
            <option :value="true">逐行相加（每行填本次发生额）</option>
          </select>
        </label>
        <p class="example">例如同一合同两行，合同金额 100 和 60，开票各 80。<br>累计开票 <b>{{rules.sumInvoices?160:80}}</b> 元，未开票 <b>{{rules.sumInvoices?0:80}}</b> 元。</p>
      </div>
      <dl>
        <dt>设备报表 · C8 至 E8</dt><dd>按合同分别加总「{{col('ar.amount')}}」「{{col('ar.received')}}」「{{col('ar.balance')}}」。应收余额应等于合同总价 − 累计收款。</dd>
        <dt>设备报表 · F8、G8</dt><dd>「{{col('ar.invoiced')}}」{{rules.sumInvoices?'按合同相加':'按合同取最大值'}}，全部为空按 0。未开票 = 合同总价 − 累计开票。</dd>
        <dt>询证函 · F10、F12</dt><dd>同合同任一行有有效的「{{col('ar.shipDate')}}」，整份合同余额计入已发货。其余计入未发货，负数保留。</dd>
        <dt>询证函 · F14</dt><dd>已发货 + 未发货 = 本函底稿余额合计。截止日只用于展示，不过滤发货和流水。</dd>
      </dl>
    </section>

    <section>
      <h3>客户明细账 → 往来明细</h3>
      <p>先按「{{col('ledger.account')}}」筛选，再用明细账「{{col('ledger.customer')}} + {{col('ledger.contract')}}」对应底稿「{{col('ar.customer')}} + {{col('ar.contract')}}」。只归入唯一匹配的函组。</p>
      <slot name="accounts" />
      <div class="control-row">
        <label>付款参考为空时
          <select v-model="rules.disableTextMatch" aria-label="付款参考为空时">
            <option :value="false">尝试从摘要唯一匹配合同号</option>
            <option :value="true">不匹配，列入异常清单</option>
          </select>
        </label>
        <label>匹配后的流水
          <select v-model="rules.keepLedgerRows" aria-label="匹配后的流水">
            <option :value="false">整理抵消和税金调整后列示</option>
            <option :value="true">逐笔保留，不抵消也不还原</option>
          </select>
        </label>
      </div>
      <dl>
        <dt>往来明细 · A8、B8</dt><dd>每份合同按「{{col('ledger.date')}}」升序，同日按原行号，空日期排最后。「{{col('ledger.text')}}」为空时按凭证类型和科目补充说明。</dd>
        <dt>往来明细 · C8、D8</dt><dd>「{{col('ledger.type')}}」为 RV、RE、DR 时，「{{col('ledger.amount')}}」按原符号记借方。其余含空类型，反号记贷方。</dd>
        <dt>往来明细 · E8 起</dt><dd>上一行余额 + 借方 − 贷方。每份合同从 0 起算，末尾加小计。流水净额单独计算，不回填函面余额。</dd>
      </dl>
      <details v-if="!rules.keepLedgerRows || !rules.disableTextMatch">
        <summary>查看摘要匹配、抵消与税金还原条件</summary>
        <p v-if="!rules.disableTextMatch">仅付款参考为空时查摘要。识别独立的 2–6 个大写字母加至少 6 位数字，或 BFGY 后至少 6 位大写字母或数字。只出现一个不同的合同号，且在该客户下唯一归属时才补配，并记录提示。</p>
        <template v-if="!rules.keepLedgerRows">
          <p>同合同内依次移除合计为零的 SA 调整、同日不同凭证且至少一笔标记反记账的等额反向对、同日同凭证合计为零的清账组（全为 AB、DA、DZ）或多笔空摘要组，以及合计为零的税金冲销组。</p>
          <p>科目 1122010020 的正数「只确认税金应收」按金额 × 113 ÷ 13 取整，恰好半元取偶数。仅当增加额合计与提前开票调整额完全相等时，才还原发票并移除调整行。整理前后净额必须相同。</p>
        </template>
      </details>
    </section>
    <section class="checks">
      <h3>生成前校验</h3>
      <label><input type="checkbox" v-model="rules.warnBalance"> 底稿每行的合同金额减收款不等于余额时，只告警并保留底稿余额（默认阻断该函）</label>
      <label><input type="checkbox" v-model="rules.blockUnmatched"> 未匹配流水阻断同客户函件，缺少客户编码时阻断整批</label>
      <label><input type="checkbox" v-model="rules.allOrNothing"> 必须整批通过才允许生成</label>
    </section>
    <p>下拉框、科目和勾选项可调整，其余计算方式固定。试算使用当前改动，发布后仅对新批次生效。</p>
  </section>
</template>

<style scoped>
.rules{font-size:13px;line-height:1.65}
.intro,.control-row{display:flex;align-items:center;gap:10px 26px;flex-wrap:wrap}
.intro{justify-content:space-between}
.rules section{border-top:1px solid var(--border-default);margin:16px 0;padding-top:4px}
.rules p{color:var(--secondary);overflow-wrap:anywhere}
.control-row{padding:12px 14px;background:var(--bg-subtle);border-radius:6px;margin:12px 0}
.control-row label{display:grid;gap:4px;font-weight:550;min-width:0}
.control-row select{font-size:13px;max-width:100%;min-width:0;font-weight:400}
.example b{color:#116443;font-size:15px}
dl{display:grid;grid-template-columns:168px minmax(0,1fr)}
dt,dd{padding:7px 8px;border-bottom:1px solid var(--bg-subtle);overflow-wrap:anywhere}
dt{font-weight:550;color:#116443}
details{margin-top:8px}
details p{margin:6px 0}
.checks label{display:block;margin:6px 0}
@media(max-width:640px){dl{grid-template-columns:1fr}dt{padding-bottom:0;border:0}.control-row{padding:10px}}
</style>
