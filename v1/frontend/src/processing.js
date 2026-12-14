import {columnGroups} from './columns.js'

export const groups={
  '客户和发函信息':{'customer.name':'客户名称','customer.code':'客户编码','entity.name':'发函单位','entity.code':'主体编码','letter.letterNo':'发函编号','letter.batchNo':'批次号','letter.cutoffDateCn':'截止日期（中文）','letter.cutoffDate':'截止日期','letter.cutoffYmd':'截止日期（点分隔）','letter.cutoffExcel':'截止日期（Excel 日期）'},
  '金额和数量':{'summary.totalBalance':'应收余额合计','summary.shippedAmount':'已发货金额','summary.unshippedAmount':'未发货金额','summary.ledgerNetAmount':'流水净额','summary.contractCount':'合同数','summary.ledgerCount':'流水笔数'},
  '合同明细':{'c.contractNo':'合同号','c.model':'型号规格','c.contractAmount':'合同总价','c.receivedAmount':'累计收款','c.receivableBalance':'应收余额','c.invoicedAmount':'累计开票','c.uninvoicedAmount':'未开票金额','c.shipDate':'发货日期'},
  '往来明细':{'l.postingDate':'凭证日期（Excel 日期）','l.docDate':'凭证日期','l.text':'摘要','l.debit':'借方','l.credit':'贷方','l.runningBalance':'滚动余额','l.note':'备注','l.contractRef':'合同参考','l.amount':'原始金额','l.glAccount':'总账科目'}
}

const names=Object.assign({},...Object.values(groups))
const defaults=Object.fromEntries(columnGroups.flatMap(g=>g.fields.map(([key,,aliases])=>[key,aliases.split(' / ')[0]])))
export const header=(columns,key)=>columns[key]?.trim() || defaults[key]

export function describeCell(text,columns={},rules={},band='') {
  const ar=(...keys)=>'底稿 · '+keys.map(k=>header(columns,'ar.'+k)).join('、')
  const ledger=(...keys)=>'明细账 · '+keys.map(k=>header(columns,'ledger.'+k)).join('、')
  const invoice=rules.sumInvoices?'按合同逐行相加':'按合同取最大值'
  const direction=ledger('type','amount')
  const split=ar('contract','shipDate','balance')
  const details={
    'customer.name':[ar('name'),'同一函组的客户名称必须一致'],
    'customer.code':[ar('customer'),'同一函组的客户编码必须一致，也是匹配明细账的依据'],
    'entity.name':['方案设置','取主体名称'],
    'entity.code':['方案设置','取主体编码'],
    'letter.letterNo':[ar('group'),'内测前缀、主体编码、截止年份和函组编号组成发函编号'],
    'letter.batchNo':['新建批次','创建时自动编号'],
    'summary.totalBalance':[ar('group','balance'),'按函组汇总余额，等于已发货 + 未发货，保留负数'],
    'summary.shippedAmount':[split,'同合同任一行有有效发货日期，整份合同的余额计入已发货'],
    'summary.unshippedAmount':[split,'同合同所有行均无有效发货日期，整份合同的余额计入未发货'],
    'summary.contractCount':[ar('contract'),'同一函组按合同号去重计数'],
    'summary.ledgerCount':[ledger('customer','contract'),'统计匹配的原始流水笔数，不含小计'],
    'summary.ledgerNetAmount':[ledger('amount'),'匹配本函的原始金额带符号求和，与函面余额分别计算'],
    'c.contractNo':[ar('contract'),'同一函组按合同号合并，按首次出现顺序列示'],
    'c.model':[ar('model'),'取同合同首个非空型号'],
    'c.contractAmount':[ar('amount'),'同一函组内，按合同号相加'],
    'c.receivedAmount':[ar('received'),'同一函组内，按合同号相加'],
    'c.receivableBalance':[ar('balance','amount','received'),'按合同汇总底稿余额，核对合同总价 − 累计收款'+(rules.warnBalance?'，不平时保留底稿余额':'，不平时阻断')],
    'c.invoicedAmount':[ar('invoiced'),invoice+'，全部为空按 0'],
    'c.uninvoicedAmount':[ar('amount','invoiced'),'合同总价 − 累计开票，开票金额'+invoice],
    'c.shipDate':[ar('shipDate'),'取同合同首个有效日期'],
    'l.postingDate':[ledger('date'),'合同内按日期升序，同日按原始行号，空日期排最后'],
    'l.docDate':[ledger('date'),'取凭证日期'],
    'l.text':[ledger('text','type','account'),'取摘要，空白时按凭证类型和科目补充说明'],
    'l.debit':[direction,'RV、RE、DR 的金额按原符号列入借方'],
    'l.credit':[direction,'除 RV、RE、DR 外的金额取反列入贷方，含类型为空的流水'],
    'l.runningBalance':[direction,'上一行余额 + 本行借方 − 本行贷方，每份合同从 0 开始'],
    'l.contractRef':[ledger('customer','contract'),rules.disableTextMatch?'只按客户和付款参考匹配':'按客户和付款参考匹配，参考为空时尝试从摘要唯一匹配'],
    'l.amount':[ledger('amount'),rules.keepLedgerRows?'逐笔保留原符号':'取整理后列示的金额，保留符号'],
    'l.glAccount':[ledger('account'),'仅纳入所选总账科目'],
    'l.note':[ledger('text'),'摘要含「全电普票」时标记，其他留空']
  }
  const keys=new Set([...text.matchAll(/\$\{([^}]+)\}/g)].map(m=>m[1]))
  return [...keys].map(key=>{
    let [source,logic]=details[key] || (key.startsWith('letter.cutoff')?['新建批次','取截止日期，仅用于展示']:['未识别字段','请重新选择'])
    if(band==='contracts' && key.startsWith('c.')){
      source=source.split('、')[0]
      logic='逐行读取底稿，不合并合同'
    }
    if(band==='ledgers' && key.startsWith('l.') && key!=='l.contractRef'){
      source=source.split('、')[0]
      logic='逐行读取已匹配的原始流水，不做抵消和税金还原'
    }
    return {name:names[key]||key,source,logic}
  })
}
