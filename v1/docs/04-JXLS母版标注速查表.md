# JXLS 母版标注速查表（财务 / IT）

从「方案设置 → 母版与主体 → 下载 JXLS 标准母版」开始。也可打开[随包标准母版](../backend/samples/jxls-m1/标准母版.xlsx)。请使用合成数据，把定稿另存为 `.xlsx`；不要混用旧版 `{{…}}` 锚点。

| 在哪里填写 | 示例 | 用途 |
|---|---|---|
| 每张表的 A1，插入普通单元格批注（非对话式评论） | `jx:area(lastCell="C8")` | 覆盖本表所有内容，包括合计、落款。每张表一个矩形。 |
| 抬头单元格 | `致：${customer.name}` | 必须出现客户名称。客户编码用 `${customer.code}`，保留前导零。 |
| 金额单元格 | `${summary.totalBalance}` | 必填；单独放一格，设置金额格式，不在表达式里拼货币单位。 |
| 合同原型行的首格批注 | `jx:each(items="contracts" var="c" lastCell="C6")` | 示例为第 6 行，循环使用该行样式。单元格可填 `${c.contractNo}`、`${c.receivableBalance}`。下一行可用 `=SUM(B6)`，三行时变为 `SUM(B6:B8)`。 |
| 往来原型行的首格批注 | `jx:each(items="ledgers" var="l" lastCell="B3")` | 例如在 A3/B3 填 `${l.glAccount}` / `${l.amount}`。 |
| 可选标题行批注 | `jx:if(condition="hasLedgers" lastCell="B2")` | 有流水才显示。另支持 `hasContracts`。条件、合同、流水使用不同的单行区域。 |

**可用字段**（均用 `${…}`）：`entity.code/name`；`customer.code/name`；`letter.letterNo/batchNo/cutoffDate/cutoffDateCn`；`summary.totalBalance/ledgerNetAmount/contractCount/ledgerCount`；合同 `c.contractNo/contractAmount/receivedAmount/receivableBalance/invoicedAmount/shipDate`；往来 `l.glAccount/contractRef/amount/docDate/text`。斜杠表示同一对象的不同字段，不是表达式语法。`docDate` 是凭证日期，不是过账日期。

**发布前核对**：选择母版 → 查看字段及批注坐标 → 分別下载 0、1、3 行样张 → 在桌面 Excel 打印预览中核对 Logo、合计、落款与分页 → 发布新版本。不替换文件会继承原版。未知字段、自由方法调用及未支持的公式不能发布。本版不推算销区、发货拆分、借贷分栏和正式函号。
