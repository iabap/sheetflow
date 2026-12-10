# -*- coding: utf-8 -*-
"""客户明细账解析（SAP 行项目导出）-> Entry 列表。

口径：
- 只把 1122010020（应收）与 2204010020（预收）计入对客余额
- 1121010050（应收票据）必须剔除，否则虚增余额（本例 950,000）
- 合同归属优先取「付款参考」，为空时回退到摘要中的合同号匹配
"""
from __future__ import annotations

import re
from dataclasses import dataclass, field
from datetime import datetime

import openpyxl

from ..util import norm_code, norm_header, to_date, to_float


@dataclass
class Entry:
    row: int
    sap_code: str
    customer: str
    date: datetime | None
    voucher: str
    vtype: str
    amount: float          # 正=借（应收增加），负=贷
    special: str
    account: str
    reversal: str
    clearing: str
    contract_ref: str
    text: str
    user: str
    category: str          # AR / ADVANCE / NOTE / OTHER
    contract: str = ""     # 归属合同（可能回退推断）

    # 发票类凭证记借方（红冲保留负号），收付款类凭证记贷方（调整行可为负）
    INVOICE_TYPES = ("RV", "RE", "DR")

    @property
    def debit(self) -> float:
        """发票类记借方（红冲保留负号）。"""
        return self.amount if self.is_invoice else 0.0

    @property
    def credit(self) -> float:
        """收付款类记贷方（调整行可为负）。"""
        return 0.0 if self.is_invoice else -self.amount

    @property
    def is_invoice(self) -> bool:
        return str(self.vtype).upper() in self.INVOICE_TYPES

    @property
    def is_reversal(self) -> bool:
        return str(self.reversal).strip().upper() == "X"


@dataclass
class Ledger:
    path: str
    entries: list[Entry] = field(default_factory=list)
    by_customer: dict[str, list[Entry]] = field(default_factory=dict)
    customer_names: dict[str, str] = field(default_factory=dict)
    warnings: list[str] = field(default_factory=list)


ALIASES = {
    "sap_code": ["客户"],
    "date": ["凭证日期"],
    "voucher": ["凭证编号"],
    "vtype": ["凭证类型"],
    "amount": ["总帐金额", "总账金额"],
    "special": ["特别总帐标志", "特别总账标志"],
    "account": ["总账科目", "总帐科目"],
    "reversal": ["反记帐", "反记账"],
    "clearing": ["清帐凭证", "清账凭证"],
    "contract_ref": ["付款参考"],
    "text": ["文本"],
    "user": ["用户名"],
    "name": ["名称1", "名称 1"],
}


def _map_columns(ws, header_row: int) -> dict[str, int]:
    raw = {}
    for c in range(1, ws.max_column + 1):
        v = ws.cell(header_row, c).value
        if isinstance(v, str) and v.strip():
            raw.setdefault(norm_header(v), c)
    cols = {}
    for f, aliases in ALIASES.items():
        for a in aliases:
            k = norm_header(a)
            if k in raw:
                cols[f] = raw[k]
                break
    missing = [f for f in ("sap_code", "date", "amount", "account") if f not in cols]
    if missing:
        raise ValueError(f"明细账缺少必需列: {missing}；实际表头={list(raw)}")
    return cols


def classify(account: str, cfg: dict) -> str:
    inc = cfg["accounts"]["include"]
    exc = cfg["accounts"]["exclude"]
    a = str(account).strip()
    if a in inc:
        return inc[a]
    if a in exc:
        return exc[a]
    return "OTHER"


CONTRACT_RE = re.compile(r"\b(BFGY[A-Z0-9]{6,}|[A-Z]{2,6}\d{6,})\b")


def load(path: str, cfg: dict) -> Ledger:
    lg_cfg = cfg["ledger"]
    wb = openpyxl.load_workbook(path, data_only=True)
    sheet = lg_cfg["sheet"] if lg_cfg["sheet"] in wb.sheetnames else wb.sheetnames[0]
    ws = wb[sheet]
    hr = lg_cfg["header_row"]
    cols = _map_columns(ws, hr)

    out = Ledger(path=path)
    for r in range(hr + 1, ws.max_row + 1):
        code_raw = ws.cell(r, cols["sap_code"]).value
        amt_raw = ws.cell(r, cols["amount"]).value
        text_raw = ws.cell(r, cols.get("text", 0)).value if "text" in cols else None
        # 合计行：无客户码、无凭证，只有金额
        if (code_raw is None or str(code_raw).strip() == "") and amt_raw is not None:
            continue
        if code_raw is None or str(code_raw).strip() == "":
            continue
        code = norm_code(code_raw)
        account = str(ws.cell(r, cols["account"]).value or "").strip()
        e = Entry(
            row=r,
            sap_code=code,
            customer=str(ws.cell(r, cols["name"]).value or "").strip() if "name" in cols else "",
            date=to_date(ws.cell(r, cols["date"]).value),
            voucher=str(ws.cell(r, cols["voucher"]).value or "").strip() if "voucher" in cols else "",
            vtype=str(ws.cell(r, cols["vtype"]).value or "").strip() if "vtype" in cols else "",
            amount=round(to_float(amt_raw), 2),
            special=str(ws.cell(r, cols["special"]).value or "").strip() if "special" in cols else "",
            account=account,
            reversal=str(ws.cell(r, cols["reversal"]).value or "").strip() if "reversal" in cols else "",
            clearing=str(ws.cell(r, cols["clearing"]).value or "").strip() if "clearing" in cols else "",
            contract_ref=str(ws.cell(r, cols["contract_ref"]).value or "").strip() if "contract_ref" in cols else "",
            text=str(text_raw or "").strip(),
            user=str(ws.cell(r, cols["user"]).value or "").strip() if "user" in cols else "",
            category=classify(account, cfg),
        )
        out.entries.append(e)
        out.by_customer.setdefault(code, []).append(e)
        if e.customer:
            out.customer_names.setdefault(code, e.customer)

    # 合同归属回退：付款参考为空 -> 摘要里的合同号
    for e in out.entries:
        if e.contract_ref:
            e.contract = e.contract_ref
        else:
            m = CONTRACT_RE.search(e.text)
            e.contract = m.group(1) if m else ""

    notes = [e for e in out.entries if e.category == "NOTE"]
    if notes:
        out.warnings.append(
            f"检出应收票据(1121010050) {len(notes)} 笔，合计 {sum(e.amount for e in notes):,.2f} 元，已剔除不计入余额"
        )
    other = [e for e in out.entries if e.category == "OTHER"]
    if other:
        out.warnings.append(f"存在 {len(other)} 笔非应收/预收科目，已忽略")
    return out


def balance_of(entries: list[Entry]) -> float:
    """对客应收余额 = 应收 + 预收（预收为负）。"""
    return round(sum(e.amount for e in entries if e.category in ("AR", "ADVANCE")), 2)
