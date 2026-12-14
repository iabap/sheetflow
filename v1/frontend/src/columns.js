export const columnGroups = [
  { name: '应收账款余额底稿', fields: [
    ['ar.group', '函分组', '询证函编号 / 编号'],
    ['ar.customer', '客户编码', 'SAP代码 / SAP 代码 / 客户编码'],
    ['ar.name', '客户名称', '客户名称'],
    ['ar.contract', '合同号', '合同号'],
    ['ar.amount', '合同金额', '合同金额'],
    ['ar.received', '累计收款', '收款合计'],
    ['ar.balance', '应收余额', '应收账款余额 / 应收帐款余额 / 余额'],
    ['ar.invoiced', '累计开票', '已开票金额 / 累计开票'],
    ['ar.zone', '销区', '销区'],
    ['ar.model', '型号规格', '型号规格 / 型号'],
    ['ar.shipDate', '发货日期', '车间发货日期 / 发货日期'],
  ] },
  { name: '客户明细账', fields: [
    ['ledger.customer', '客户编码', '客户 / 客户编码'],
    ['ledger.contract', '合同参考', '付款参考'],
    ['ledger.amount', '明细金额', '总帐金额 / 总账金额'],
    ['ledger.account', '总账科目', '总账科目 / 总帐科目'],
    ['ledger.date', '凭证日期', '凭证日期'],
    ['ledger.type', '凭证类型', '凭证类型'],
    ['ledger.voucher', '凭证编号', '凭证编号'],
    ['ledger.reversal', '反记账', '反记账 / 反记帐'],
    ['ledger.text', '摘要', '文本'],
  ] },
]

const keys = columnGroups.flatMap(group => group.fields.map(([key]) => key))

export function parseColumns(value) {
  const data = typeof value === 'string' && value.trim() ? JSON.parse(value) : {}
  if (!data || typeof data !== 'object' || Array.isArray(data)) throw new Error('列映射须为 JSON 对象。')
  return Object.fromEntries(keys.map((key) => {
    if (key in data && typeof data[key] !== 'string') throw new Error(`列映射 ${key} 应为表头文本。`)
    return [key, data[key] ?? '']
  }))
}

export function serializeColumns(columns) {
  return JSON.stringify(Object.fromEntries(keys.map(key => [key, (columns[key] || '').trim()]).filter(([, value]) => value)))
}

export function normalizeAccounts(value) {
  return value.split(/[,，]/).map(part => part.trim()).filter(Boolean).join(',')
}
