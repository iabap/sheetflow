# -*- coding: utf-8 -*-
"""客户级聚合：把余额表合同 + 明细账流水组装成一封函所需的全部数据，并做勾稽校验。"""
from __future__ import annotations

from dataclasses import dataclass, field

from ..parsers.ar_balance import ArBalance, Contract
from ..parsers.ledger import Entry, Ledger, balance_of
from . import filters
from .gap import GapReport, explain_gap
from ..util import money


@dataclass
class LedgerBlock:
    contract: str
    entries: list[Entry]
    debit: float
    credit: float

    @property
    def net(self) -> float:
        return money(self.debit - self.credit)


@dataclass
class CustomerPackage:
    sap_code: str
    name: str
    contracts: list[Contract]
    blocks: list[LedgerBlock]
    amt_shipped: float
    amt_unshipped: float
    ar_total: float
    ledger_total: float
    alerts: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)
    gap: GapReport | None = None
    excluded_entries: list[Entry] = field(default_factory=list)

    @property
    def total(self) -> float:
        return money(self.amt_shipped + self.amt_unshipped)

    @property
    def ok(self) -> bool:
        return not self.alerts


def _split_shipped(contracts: list[Contract], negative_as_unshipped: bool):
    """已发货/未发货拆分，一律保留符号。

    预收（负余额）计入未发货并保持负值，使 F10+F12 恒等于账面余额，
    从而与设备报表 E 列合计、往来明细合计三方一致。
    """
    shipped = 0.0
    unshipped = 0.0
    for c in contracts:
        if c.balance > 0 and c.shipped:
            shipped += c.balance
        else:
            unshipped += c.balance
    return money(shipped), money(unshipped)


def build(sap_code: str, ar: ArBalance, lg: Ledger, cfg: dict) -> CustomerPackage:
    contracts = sorted(ar.by_customer.get(sap_code, []), key=lambda c: (str(c.order_month), c.contract_no))
    raw_entries = [e for e in lg.by_customer.get(sap_code, []) if e.category in ("AR", "ADVANCE")]
    excluded = [e for e in lg.by_customer.get(sap_code, []) if e.category not in ("AR", "ADVANCE")]
    # 差异归因基于账面原始流水（不受列示规则影响）
    gap = explain_gap(contracts, raw_entries)
    entries = list(raw_entries)
    entries, filtered_out, fstats = filters.apply(entries, cfg.get("ledger_rules") or {})
    excluded.extend(filtered_out)

    # 按合同分块，保持余额表合同顺序；未归属的放最后
    order = list(dict.fromkeys(c.contract_no for c in contracts))   # 同合同多行去重
    bucket: dict[str, list[Entry]] = {}
    for e in entries:
        key = e.contract or "未指定合同"
        bucket.setdefault(key, []).append(e)
    blocks: list[LedgerBlock] = []
    for cn in order + [k for k in bucket if k not in order]:
        rows = bucket.get(cn)
        if not rows:
            continue
        rows.sort(key=lambda x: (x.date or x.date is None and 0, x.row))
        rows.sort(key=lambda x: (x.date.isoformat() if x.date else "9999", x.row))
        blocks.append(
            LedgerBlock(
                contract=cn,
                entries=rows,
                debit=money(sum(e.debit for e in rows)),
                credit=money(sum(e.credit for e in rows)),
            )
        )

    # 往来明细只列示余额表在册合同；明细账中属于历史已结清合同的流水单列（净额应为 0）
    in_book = {c.contract_no for c in contracts}
    kept = [b for b in blocks if b.contract in in_book]
    extras = [b for b in blocks if b.contract not in in_book]
    extra_net = money(sum(b.net for b in extras))
    blocks = kept

    name = ar.customer_names.get(sap_code) or lg.customer_names.get(sap_code, "")
    shipped, unshipped = _split_shipped(contracts, cfg["scope"]["negative_as_unshipped"])
    ar_total = money(sum(c.balance for c in contracts))
    ledger_total = balance_of(entries)

    pkg = CustomerPackage(
        sap_code=sap_code,
        name=name,
        contracts=contracts,
        blocks=blocks,
        amt_shipped=shipped,
        amt_unshipped=unshipped,
        ar_total=ar_total,
        ledger_total=ledger_total,
        excluded_entries=excluded,
        gap=gap,
    )

    # ---- 勾稽校验 ----
    if abs(ar_total - ledger_total) > 0.01:
        pkg.alerts.append(f"余额表 {ar_total:,.2f} ≠ 明细账 {ledger_total:,.2f}（差 {ar_total - ledger_total:,.2f}）")
    if abs(pkg.total - ar_total) > 0.01:
        pkg.alerts.append(f"函面合计 {pkg.total:,.2f} ≠ 合同余额合计 {ar_total:,.2f}")
    block_net = money(sum(b.net for b in blocks))
    if abs(block_net + extra_net - ledger_total) > 0.01:
        pkg.alerts.append(f"往来明细分块净额 {block_net:,.2f} + 非台账块 {extra_net:,.2f} ≠ 明细账 {ledger_total:,.2f}")
    if not contracts:
        pkg.alerts.append("余额表中无该客户合同行")
    if not entries and ar_total != 0:
        pkg.alerts.append("明细账无该客户流水，无法列示往来明细（需人工补）")
    if extras and abs(extra_net) > 0.01:
        pkg.alerts.append(
            f"明细账中 {len(extras)} 个非台账合同块（{', '.join(b.contract for b in extras[:3])}）"
            f"净额 {extra_net:,.2f}，余额表无对应合同行，需核对"
        )
    unknown = [e for e in entries if not e.contract]
    if unknown:
        pkg.alerts.append(f"{len(unknown)} 笔流水未能归属合同，已归入「未指定合同」块")
    if not gap.explained:
        pkg.alerts.append(
            f"差额 {gap.total_diff:,.2f} 无法完全归因，残差 {gap.residual:,.2f}（需逐笔核对凭证）"
        )
    vh = filters.vtype_hint(fstats)
    if vh:
        pkg.warnings.append(vh)
    pair_msg = filters.check_pair(fstats)
    if pair_msg:
        # 余额已对平，仅列示口径需人工确认 -> 提示而非阻断
        (pkg.alerts if abs(ar_total - ledger_total) > 0.01 else pkg.warnings).append(pair_msg)
    return pkg


def list_customers(ar: ArBalance, cfg: dict) -> list[str]:
    need = cfg["scope"]["require_nonzero_balance"]
    codes = []
    for code, rows in ar.by_customer.items():
        bal = sum(c.balance for c in rows)
        if need and abs(bal) < 0.005:
            continue
        codes.append(code)
    return sorted(codes, key=lambda k: (-abs(sum(c.balance for c in ar.by_customer[k])), k))
