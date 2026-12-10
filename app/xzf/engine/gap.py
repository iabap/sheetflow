# -*- coding: utf-8 -*-
"""差异归因引擎：把「余额表 - 明细账」的差额拆成可解释的分量。

核心恒等式（逐合同、逐客户均成立）：

    余额表余额 - 明细账余额
  = (CR - AR) + (CS - ADV)
  = 未开票/未确认应收差  +  预收口径差

- CR = 余额表「余额」列（应收借方，万元×10000）
- CS = 余额表「预收」列（贷方为负）
- AR = 明细账 1122010020 净额
- ADV = 明细账 2204010020 净额

因此不存在「取数遗漏」这类不可解释的差异：
差额要么是余额表按合同履约口径计入、总账尚未确认的应收（未开票），
要么是两表预收金额本身不一致，要么是余额表已不再列示的历史合同。
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from ..util import money

KIND_LABEL = {
    "CLEAN": "一致",
    "NO_LEDGER": "明细账无该合同凭证",
    "UNINVOICED": "应收差为主（未开票/未确认）",
    "PRESALE": "预收差为主（收款科目归属不同）",
    "MIXED": "应收差与预收差并存",
    "CLOSED": "余额表无该合同（历史/已结清）",
}


@dataclass
class ContractGap:
    contract: str
    book_cr: float = 0.0
    book_cs: float = 0.0
    ledger_ar: float = 0.0
    ledger_adv: float = 0.0
    uninvoiced: float = 0.0     # 余额表未开票金额（HA）
    amount: float = 0.0         # 合同金额
    invoiced: float = 0.0       # 累计开票
    ship_date: Any = None
    rows: int = 0
    in_book: bool = False      # 合同号是否出现在余额表（与"余额为0"区分）

    @property
    def book(self) -> float:
        return money(self.book_cr + self.book_cs)

    @property
    def ledger(self) -> float:
        return money(self.ledger_ar + self.ledger_adv)

    @property
    def diff(self) -> float:
        return money(self.book - self.ledger)

    @property
    def ar_gap(self) -> float:
        """应收差：余额表 CR 与总账 1122010020 净额之差。"""
        return money(self.book_cr - self.ledger_ar)

    @property
    def adv_gap(self) -> float:
        """预收差：余额表 CS 与总账 2204010020 净额之差。"""
        return money(self.book_cs - self.ledger_adv)

    # 兼容旧名
    uninvoiced_gap = ar_gap
    presale_gap = adv_gap

    @property
    def kind(self) -> str:
        if not self.in_book:
            return "CLOSED"
        if self.rows == 0 and self.book == 0:
            return "CLEAN"
        if self.rows == 0:
            return "NO_LEDGER"
        if abs(self.diff) < 0.01:
            return "CLEAN"
        ug, pg = abs(self.ar_gap), abs(self.adv_gap)
        if ug > 1 and pg > 1:
            return "MIXED"
        return "PRESALE" if pg >= ug else "UNINVOICED"

    @property
    def explain(self) -> str:
        k = self.kind
        if k == "CLEAN":
            return ""
        if k == "CLOSED":
            return f"余额表已无该合同，明细账仍有净额 {self.ledger:,.2f}（历史/已结清合同未清理）"
        if k == "NO_LEDGER":
            return f"明细账无该合同任何凭证，余额表挂账 {self.book:,.2f}（未开票 {self.uninvoiced:,.2f}）"
        if k == "UNINVOICED":
            tail = f"；该合同未开票 {self.uninvoiced:,.2f}" if self.uninvoiced else ""
            return f"应收差 {self.ar_gap:,.2f}（余额表CR {self.book_cr:,.2f} vs 总账应收 {self.ledger_ar:,.2f}）{tail}"
        if k == "PRESALE":
            return f"预收差 {self.adv_gap:,.2f}（余额表CS {self.book_cs:,.2f} vs 总账预收 {self.ledger_adv:,.2f}）"
        return (f"应收差 {self.ar_gap:,.2f} + 预收差 {self.adv_gap:,.2f}"
                f"（合计 {self.diff:,.2f}）")


@dataclass
class GapReport:
    items: list[ContractGap] = field(default_factory=list)
    ar_gap: float = 0.0
    adv_gap: float = 0.0
    closed_gap: float = 0.0
    total_diff: float = 0.0
    residual: float = 0.0

    @property
    def explained(self) -> bool:
        return abs(self.residual) < 0.01

    @property
    def dirty(self) -> list[ContractGap]:
        return [i for i in self.items if i.kind != "CLEAN"]

    def summary(self) -> str:
        d = self.dirty
        if not d:
            return "完全对应"
        parts = []
        if abs(self.ar_gap) > 0.01:
            parts.append(f"应收差 {self.ar_gap:,.2f}")
        if abs(self.adv_gap) > 0.01:
            parts.append(f"预收差 {self.adv_gap:,.2f}")
        if abs(self.closed_gap) > 0.01:
            parts.append(f"历史合同 {self.closed_gap:,.2f}")
        return "；".join(parts) if parts else "差额无法拆分"


def explain_gap(contracts: list, entries: list) -> GapReport:
    """按合同号合并两表数据并归因。contracts=余额表合同行，entries=明细账 AR+ADVANCE 行。"""
    book: dict[str, ContractGap] = {}
    for c in contracts:
        g = book.setdefault(c.contract_no, ContractGap(contract=c.contract_no, in_book=True))
        g.in_book = True
        g.book_cr = money(g.book_cr + c.cr)
        g.book_cs = money(g.book_cs + c.cs)
        g.uninvoiced = money(g.uninvoiced + c.uninvoiced)
        g.amount = money(g.amount + c.amount)
        g.invoiced = money(g.invoiced + c.invoiced)
        if c.ship_date and not g.ship_date:
            g.ship_date = c.ship_date

    order = list(book.keys())
    for e in entries:
        key = e.contract or "未归属"
        g = book.get(key)
        if g is None:
            g = book[key] = ContractGap(contract=key)
            order.append(key)
        if e.category == "AR":
            g.ledger_ar = money(g.ledger_ar + e.amount)
        else:
            g.ledger_adv = money(g.ledger_adv + e.amount)
        g.rows += 1

    rep = GapReport(items=[book[k] for k in order])
    rep.ar_gap = money(sum(i.ar_gap for i in rep.items))
    rep.adv_gap = money(sum(i.adv_gap for i in rep.items))
    rep.closed_gap = money(sum(i.ledger for i in rep.items if i.kind == "CLOSED"))
    rep.total_diff = money(sum(i.diff for i in rep.items))
    # closed 的差额已包含在 (CR-AR)+(CS-ADV) 之中，不重复扣减
    rep.residual = money(rep.total_diff - rep.ar_gap - rep.adv_gap)
    return rep
