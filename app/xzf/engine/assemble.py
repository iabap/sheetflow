# -*- coding: utf-8 -*-
"""按「询证函编号」组装一封函：合并同合同多行、拆分已发/未发货。"""
from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime

from ..parsers.ar_import import ArImport, ImportRow
from ..util import money


@dataclass
class MergedContract:
    contract_no: str
    model: str = ""
    amount: float = 0.0        # 合同总价 C
    received: float = 0.0      # 累计收款 D
    invoiced: float = 0.0      # 累计开票 F
    ship_date: datetime | None = None
    rows: int = 0
    sap_code: str = ""
    customer: str = ""

    @property
    def balance(self) -> float:
        """应收余额 E —— 由 C−D 计算，与底稿「应收账款余额」列一致。"""
        return money(self.amount - self.received)

    @property
    def uninvoiced(self) -> float:
        """未开票金额 G —— C−F。"""
        return money(self.amount - self.invoiced)

    @property
    def shipped(self) -> bool:
        return self.ship_date is not None


@dataclass
class Letter:
    no: int
    sap: str
    customer: str
    zone: str
    contracts: list[MergedContract] = field(default_factory=list)
    blocks: list = field(default_factory=list)      # 往来明细块（由外部注入）
    amt_shipped: float = 0.0
    amt_unshipped: float = 0.0
    ledger_total: float = 0.0
    alerts: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)
    gap: object | None = None

    @property
    def name(self) -> str:
        return self.customer

    @property
    def total(self) -> float:
        return money(self.amt_shipped + self.amt_unshipped)

    @property
    def ar_total(self) -> float:
        return money(sum(c.balance for c in self.contracts))

    @property
    def ok(self) -> bool:
        return not self.alerts


def merge(rows: list[ImportRow]) -> Letter:
    assert rows, "empty rows"
    head = rows[0]
    letter = Letter(no=head.no, sap=head.sap, customer=head.customer, zone=head.zone)

    order: list[str] = []
    bucket: dict[str, list[ImportRow]] = {}
    for r in rows:
        if r.contract_no not in bucket:
            order.append(r.contract_no)
            bucket[r.contract_no] = []
        bucket[r.contract_no].append(r)

    for cn in order:
        grp = bucket[cn]
        mc = MergedContract(
            contract_no=cn,
            sap_code=grp[0].sap,
            customer=grp[0].customer,
            amount=money(sum(g.amount for g in grp)),
            received=money(sum(g.received for g in grp)),
            # 同合同多行时「已开票金额」为合同级重复填列，取最大值，不可求和
            invoiced=money(max(g.invoiced for g in grp)),
            ship_date=next((g.ship_date for g in grp if g.ship_date), None),
            rows=len(grp),
        )
        letter.contracts.append(mc)

    letter.amt_shipped = money(sum(c.balance for c in letter.contracts if c.shipped))
    letter.amt_unshipped = money(sum(c.balance for c in letter.contracts if not c.shipped))

    # 校验：合并后余额应等于底稿「应收账款余额」合计
    src = money(sum(r.balance for r in rows))
    if abs(letter.total - src) > 0.01:
        letter.alerts.append(f"函面合计 {letter.total:,.2f} ≠ 底稿余额合计 {src:,.2f}")
    if not letter.contracts:
        letter.alerts.append("该编号下无合同行")
    return letter


def build_all(ar: ArImport) -> list[Letter]:
    return [merge(rows) for _, rows in sorted(ar.groups.items(), key=lambda kv: kv[0])]


def build_blocks(sap_code: str, contract_order: list[str], lg, cfg, include_all: bool = False, whitelist=None) -> list:
    """往来明细块：FBL5N 流水按合同分块。

    与旧流程的区别：不再要求与余额表对平（用户口径：往来明细按 FBL5N 制作，
    金额允许与应收账款余额不一致），因此不剔除「非台账合同」块，全部列示。
    """
    from .aggregate import LedgerBlock
    from . import filters

    entries = [e for e in lg.by_customer.get(sap_code, []) if e.category in ("AR", "ADVANCE")]
    kept, _dropped, _stats = filters.apply(entries, cfg.get("ledger_rules") or {})

    bucket: dict[str, list] = {}
    for e in kept:
        bucket.setdefault(e.contract or "未指定合同", []).append(e)

    # 一客户一函：列全部流水（含有余额但未进底稿的历史合同）
    # 一客户拆多函：只列本函合同，避免同一份流水挂到多封函上
    allowed = set(contract_order) | set(whitelist or ())
    if include_all:
        order = [c for c in contract_order if c in bucket]
        # 追加「余额表在册合同」的流水；余额表也没有的历史合同块不列示
        order += [k for k in bucket if k not in order and k in allowed]
    else:
        order = [c for c in contract_order if c in bucket]
    if not order:
        order = list(bucket.keys())

    blocks = []
    for cn in order:
        rows = sorted(bucket[cn], key=lambda x: (x.date.isoformat() if x.date else "9999", x.row))
        blocks.append(
            LedgerBlock(
                contract=cn,
                entries=rows,
                debit=money(sum(e.debit for e in rows)),
                credit=money(sum(e.credit for e in rows)),
            )
        )
    return blocks
