# -*- coding: utf-8 -*-
"""应收账款余额导入底稿解析（替代原「应收余额表」）。

底稿结构（一行一个合同）：
    询证函编号 | 销区 | SAP代码 | 客户名称 | 合同号 | 合同金额 | 收款合计 |
    车间发货日期 | 应收账款余额 | 已开票金额

口径：
- 金额单位：元（无需换算）
- 应收账款余额 = 合同金额 − 收款合计（全行成立，作为校验）
- 车间发货日期为空 ⇒ 未发货，函面金额计入「未发货」
- 出函单位 = 询证函编号（同一客户可拆多个编号，各自独立出函）
"""
from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass, field
from datetime import datetime

import openpyxl

from ..util import norm_code, norm_header, to_date, to_float

FIELD_ALIASES = {
    "no": ["询证函编号", "编号"],
    "zone": ["销区"],
    "sap": ["SAP代码", "SAP 代码", "客户编码"],
    "customer": ["客户名称"],
    "contract_no": ["合同号"],
    "amount": ["合同金额"],
    "received": ["收款合计"],
    "ship_date": ["车间发货日期", "发货日期"],
    "balance": ["应收账款余额", "应收帐款余额", "余额"],
    "invoiced": ["已开票金额", "累计开票"],
}
REQUIRED = ("no", "sap", "customer", "contract_no", "amount", "received")


@dataclass
class ImportRow:
    no: int
    zone: str
    sap: str
    customer: str
    contract_no: str
    amount: float
    received: float
    ship_date: datetime | None
    balance: float
    invoiced: float
    row: int

    @property
    def shipped(self) -> bool:
        return self.ship_date is not None

    @property
    def calc_balance(self) -> float:
        return round(self.amount - self.received, 2)


@dataclass
class ArImport:
    path: str
    rows: list[ImportRow] = field(default_factory=list)
    groups: dict[int, list[ImportRow]] = field(default_factory=dict)
    warnings: list[str] = field(default_factory=list)

    @property
    def total_balance(self) -> float:
        return round(sum(r.balance for r in self.rows), 2)

    def customer_of(self, no: int) -> str:
        rows = self.groups.get(no) or []
        return rows[0].customer if rows else ""


def _header_row(ws, scan: int = 6) -> int:
    for r in range(1, scan + 1):
        for c in range(1, min(ws.max_column, 30) + 1):
            v = ws.cell(r, c).value
            if isinstance(v, str) and norm_header(v) in ("询证函编号", "编号"):
                return r
    raise ValueError("未找到含「询证函编号」的表头行")


def _map_cols(ws, hr: int) -> dict[str, int]:
    raw = {}
    for c in range(1, ws.max_column + 1):
        v = ws.cell(hr, c).value
        if isinstance(v, str) and v.strip():
            raw.setdefault(norm_header(v), c)
    cols = {}
    for f, aliases in FIELD_ALIASES.items():
        for a in aliases:
            k = norm_header(a)
            if k in raw:
                cols[f] = raw[k]
                break
    missing = [f for f in REQUIRED if f not in cols]
    if missing:
        raise ValueError(f"导入底稿缺少必需列: {missing}；实际={list(raw)}")
    return cols


def load(path: str) -> ArImport:
    wb = openpyxl.load_workbook(path, data_only=True)
    ws = wb[wb.sheetnames[0]]
    hr = _header_row(ws)
    cols = _map_cols(ws, hr)

    out = ArImport(path=path)
    mismatch = 0
    for r in range(hr + 1, ws.max_row + 1):
        cn = ws.cell(r, cols["contract_no"]).value
        if cn is None or str(cn).strip() == "":
            continue
        g = lambda f, d=None: ws.cell(r, cols[f]).value if f in cols else d  # noqa: E731
        no_raw = g("no")
        try:
            no = int(float(no_raw))
        except (TypeError, ValueError):
            out.warnings.append(f"第 {r} 行询证函编号无法识别：{no_raw!r}，已跳过")
            continue
        row = ImportRow(
            no=no,
            zone=str(g("zone") or "").strip(),
            sap=norm_code(g("sap")),
            customer=str(g("customer") or "").strip(),
            contract_no=str(cn).strip(),
            amount=round(to_float(g("amount")), 2),
            received=round(to_float(g("received")), 2),
            ship_date=to_date(g("ship_date")),
            balance=round(to_float(g("balance")), 2),
            invoiced=round(to_float(g("invoiced")), 2),
            row=r,
        )
        if abs(row.balance - row.calc_balance) > 0.01:
            mismatch += 1
            out.warnings.append(
                f"行{r} 合同{row.contract_no}：余额 {row.balance:,.2f} ≠ 合同额−收款 {row.calc_balance:,.2f}"
            )
        out.rows.append(row)
        out.groups.setdefault(no, []).append(row)

    if mismatch:
        out.warnings.append(f"共 {mismatch} 行「应收账款余额」与「合同金额−收款合计」不等，请复核底稿")
    return out
