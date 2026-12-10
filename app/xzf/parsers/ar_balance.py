# -*- coding: utf-8 -*-
"""应收余额表解析：合同级台账 -> Contract 列表 + 客户聚合。

设计要点：
- 列定位全部按表头文本，不硬编码列字母（换月/加列不失效）
- 客户键 SAP代码 做字符串归一（原表 68 条文本 / 49 条数字混存）
- 金额统一换算为元，四舍五入 2 位
- 跳过合计行、空行；不使用「已结算项目」等归档表
"""
from __future__ import annotations

import re
from dataclasses import dataclass, field
from datetime import datetime
from typing import Any

import openpyxl

from ..util import norm_code, to_date, to_float, norm_header


@dataclass
class Contract:
    sap_code: str
    customer: str
    contract_no: str
    model: str
    amount: float          # 合同金额（元）
    received: float        # 累计收款（元）
    balance: float         # 应收余额（元）
    invoiced: float        # 累计开票（元）
    uninvoiced: float      # 未开票（元）
    ship_date: datetime | None
    order_month: Any
    zone_code: str
    office: str
    aging_days: Any
    overdue: float
    presale: float         # 预收（元，CS 列，负值）
    cr: float = 0.0        # 余额列（应收借方）
    cs: float = 0.0        # 预收列（贷方，负值）
    row: int = 0

    @property
    def shipped(self) -> bool:
        return self.ship_date is not None


@dataclass
class ArBalance:
    path: str
    sheet: str
    cutoff: datetime | None
    contracts: list[Contract] = field(default_factory=list)
    by_customer: dict[str, list[Contract]] = field(default_factory=dict)
    customer_names: dict[str, str] = field(default_factory=dict)
    total_balance: float = 0.0
    warnings: list[str] = field(default_factory=list)


# 字段 -> 候选表头文本（容错全/半角括号、空白）
FIELD_ALIASES = {
    "contract_no": ["合同号"],
    "sap_code": ["SAP代码", "SAP 代码", "客户编码"],
    "customer": ["客户名称"],
    "model": ["产品型号"],
    "amount_wan": ["金额(万元)", "金额（万元）"],
    "received_wan": ["收款合计"],
    "balance_wan": ["余额"],
    "invoiced": ["累计开票"],
    "uninvoiced": ["未开票金额"],
    "ship_date": ["发货日期(确认考核）", "发货日期（确认考核）", "发货日期(确认考核)"],
    "zone_code": ["销区编码"],
    "office": ["办事处"],
    "order_month": ["接单月份"],
    "aging_days": ["应收账龄"],
    "overdue": ["逾期金额合计"],
    "presale_wan": ["预收"],
}


def _find_header_row(ws, scan: int, key: str) -> int:
    for r in range(1, scan + 1):
        for c in range(1, min(ws.max_column, 60) + 1):
            v = ws.cell(r, c).value
            if isinstance(v, str) and key in v:
                return r
    raise ValueError(f"未找到含「{key}」的表头行")


def _map_columns(ws, header_row: int) -> dict[str, int]:
    raw = {}
    for c in range(1, ws.max_column + 1):
        v = ws.cell(header_row, c).value
        if isinstance(v, str) and v.strip():
            raw.setdefault(norm_header(v), c)
    cols = {}
    for field_name, aliases in FIELD_ALIASES.items():
        for a in aliases:
            key = norm_header(a)
            if key in raw:
                cols[field_name] = raw[key]
                break
    missing = [f for f in ("sap_code", "customer", "contract_no", "balance_wan") if f not in cols]
    if missing:
        raise ValueError(f"余额表缺少必需列: {missing}；实际表头={list(raw)[:30]}")
    return cols


def _find_cutoff(ws, header_row: int, cols: dict[str, int]) -> datetime | None:
    """基准日藏在表头右侧的孤立单元格（本例 CZ1），扫表头行右侧找日期。"""
    start = max(cols.values()) + 1
    for c in range(start, ws.max_column + 1):
        v = ws.cell(header_row, c).value
        if isinstance(v, datetime):
            return v
    # 兜底：整表扫一次
    for row in ws.iter_rows(min_row=1, max_row=header_row):
        for cell in row:
            if isinstance(cell.value, datetime):
                return cell.value
    return None


def load(path: str, cfg: dict) -> ArBalance:
    ar_cfg = cfg["ar_balance"]
    wan = cfg["units"]["wan_to_yuan"]
    wb = openpyxl.load_workbook(path, data_only=True)
    if ar_cfg["sheet"] not in wb.sheetnames:
        raise ValueError(f"找不到工作表「{ar_cfg['sheet']}」，实际={wb.sheetnames}")
    ws = wb[ar_cfg["sheet"]]

    hr = _find_header_row(ws, ar_cfg["header_scan_rows"], ar_cfg["header_key"])
    cols = _map_columns(ws, hr)
    cutoff = _find_cutoff(ws, hr, cols)

    out = ArBalance(path=path, sheet=ar_cfg["sheet"], cutoff=cutoff)
    footer = ar_cfg.get("footer_key", "合计")
    mixed_code = 0

    for r in range(hr + 1, ws.max_row + 1):
        first = ws.cell(r, 1).value
        if isinstance(first, str) and footer in first:
            break
        code_raw = ws.cell(r, cols["sap_code"]).value
        if code_raw is None or str(code_raw).strip() == "":
            continue
        if not isinstance(code_raw, str):
            mixed_code += 1
        code = norm_code(code_raw)
        g = lambda f, default=None: ws.cell(r, cols[f]).value if f in cols else default  # noqa: E731
        c = Contract(
            sap_code=code,
            customer=str(ws.cell(r, cols["customer"]).value or "").strip(),
            contract_no=str(g("contract_no") or "").strip(),
            model=str(g("model") or "").strip(),
            amount=round(to_float(g("amount_wan")) * wan, 2),
            received=round(to_float(g("received_wan")) * wan, 2),
            balance=round((to_float(g("balance_wan")) + to_float(g("presale_wan"))) * wan, 2),
            invoiced=round(to_float(g("invoiced")), 2),
            uninvoiced=round(to_float(g("uninvoiced")) * wan, 2),   # HA 列为万元
            ship_date=to_date(g("ship_date")),
            order_month=g("order_month"),
            zone_code=str(g("zone_code") or "").strip(),
            office=str(g("office") or "").strip(),
            aging_days=g("aging_days"),
            overdue=round(to_float(g("overdue")) * wan, 2),
            presale=round(to_float(g("presale_wan")) * wan, 2),
            cr=round(to_float(g("balance_wan")) * wan, 2),
            cs=round(to_float(g("presale_wan")) * wan, 2),
            row=r,
        )
        out.contracts.append(c)
        out.by_customer.setdefault(code, []).append(c)
        out.customer_names.setdefault(code, c.customer)

    out.total_balance = round(sum(c.balance for c in out.contracts), 2)
    if mixed_code:
        out.warnings.append(f"SAP代码存在 {mixed_code} 条数值型，已统一转文本比对")
    if cutoff is None:
        out.warnings.append("未定位到计算基准日，需人工指定 --cutoff")
    return out
