# -*- coding: utf-8 -*-
"""往来明细列示口径：把会计流水重述为对客业务流水。

三类规则（均可配置，不改变期末余额）：
1. drop_vtype        —— 剔除以 SA 为代表的"预收转应收"内部重分类，其借贷对手同行等额，净额恒为 0
2. drop_zero_pairs   —— 剔除同日、同额、反号且含红冲的即时更正对，净额恒为 0
3. drop_text_match   —— 剔除"提前开票未确认应收/冲销税金"等过渡性调整行
4. restore_tax_only  —— 把"只确认税金"的发票行还原为票面价税合计

3 与 4 是成对的：调整行净额必须等于还原增额，否则余额会失真 —— 由 balance_delta 显式校验。
"""
from __future__ import annotations

import re

from ..parsers.ledger import Entry

DEFAULT_VAT = 0.13


def _clean_text(t: str) -> str:
    """去掉摘要末尾的业务注释括号（如「（提前开票只确认税金应收）」）。"""
    return re.sub(r"[（(][^（）()]*(?:税金|提前开票)[^（）()]*[）)]\s*$", "", t).strip()


def drop_empty_zero_groups(entries: list[Entry]) -> tuple[list[Entry], list[Entry]]:
    """剔除「净额为 0 且全部无摘要」的凭证组。

    SAP 清账凭证（AB/DA/DZ）通常不带文本，同日同凭证内一正一负，
    属系统清账动作，无对客业务内容。与「红冲重开」的区别在于后者至少有一行
    带发票号等文本，故不会被误剔。
    """
    from collections import defaultdict

    groups: dict[tuple, list[Entry]] = defaultdict(list)
    for e in entries:
        groups[(e.voucher, e.date)].append(e)

    drop_ids: set[int] = set()
    for rows in groups.values():
        if len(rows) < 2:
            continue
        if abs(sum(r.amount for r in rows)) > 0.01:
            continue
        if any(r.text.strip() for r in rows):
            continue
        drop_ids.update(id(r) for r in rows)

    keep = [e for e in entries if id(e) not in drop_ids]
    gone = [e for e in entries if id(e) in drop_ids]
    return keep, gone


CLEARING_TYPES = ("AB", "DA", "DZ")


def drop_clearing_vouchers(entries: list[Entry]) -> tuple[list[Entry], list[Entry]]:
    """清账凭证（AB/DA/DZ）若整张凭证净额为 0，整张剔除。

    这类凭证是「预收转应收」「清账并冲销」等系统动作，借贷对手同行等额，
    对客往来无实质内容；摘要有时带「预收转应收 清账」字样，故不能只靠空摘要判断。
    """
    from collections import defaultdict

    groups: dict[tuple, list[Entry]] = defaultdict(list)
    for e in entries:
        groups[(e.voucher, e.date)].append(e)

    drop_ids: set[int] = set()
    for rows in groups.values():
        if not rows or str(rows[0].vtype).upper() not in CLEARING_TYPES:
            continue
        if abs(sum(r.amount for r in rows)) > 0.01:
            continue
        drop_ids.update(id(r) for r in rows)

    keep = [e for e in entries if id(e) not in drop_ids]
    gone = [e for e in entries if id(e) in drop_ids]
    return keep, gone


TAX_ADJ_RE = __import__("re").compile(r"只确认税金|冲销提前开票已确认销项")


def drop_adjust_pairs(entries: list[Entry], dropped: list[Entry]) -> list[Entry]:
    """「收款 → 后期调整」跨日红冲对：同合同、同额反号、其中一行摘要含"调整"。

    人工函不列这类行（收款已列示，调整只是把款项在合同/科目间挪位，净额为 0）。
    必须同时满足"含调整 + 含红冲 + 净额 0"，避免误伤正常的等额收付。
    """
    used: set[int] = set()
    for i, a in enumerate(entries):
        if i in used or a.amount == 0:
            continue
        for j in range(i + 1, len(entries)):
            b = entries[j]
            if j in used or b.amount == 0:
                continue
            if a.contract != b.contract:
                continue
            if abs(a.amount + b.amount) > 0.005:
                continue
            if not (a.is_reversal or b.is_reversal):
                continue
            if "调整" not in a.text and "调整" not in b.text:
                continue
            if a.date == b.date:
                continue
            used.update((i, j))
            dropped.extend([a, b])
            break
    return [e for i, e in enumerate(entries) if i not in used]


def drop_tax_adjust_pairs(entries: list[Entry], dropped: list[Entry]) -> list[Entry]:
    """剔除「只确认税金 / 冲销提前开票已确认销项」这一对中间调整行（净额须为 0）。"""
    grp = [e for e in entries if TAX_ADJ_RE.search(e.text)]
    if not grp or abs(sum(e.amount for e in grp)) > 0.01:
        return entries
    ids = {id(e) for e in grp}
    dropped.extend(grp)
    return [e for e in entries if id(e) not in ids]


def apply(entries: list[Entry], rules: dict) -> tuple[list[Entry], list[Entry], dict]:
    dropped: list[Entry] = []
    keep = list(entries)
    stats = {"restored": 0, "restore_delta": 0.0, "dropped_adjust": 0.0}

    # 1) 凭证类型 —— 仅当这批凭证自身净额为 0 时才剔除
    #    对手科目未纳入范围时（如对方走 1122010010），SA 是单边的，剔除会破坏余额
    drop_vtypes = {str(v).upper() for v in (rules.get("drop_vtype") or [])}
    if drop_vtypes:
        remain, cand = [], []
        for e in keep:
            (cand if e.vtype.upper() in drop_vtypes else remain).append(e)
        cand_net = round(sum(e.amount for e in cand), 2)
        if not cand or abs(cand_net) <= 0.01:
            dropped.extend(cand)
            keep = remain
        else:
            stats["vtype_kept"] = {"n": len(cand), "net": cand_net}
            keep = remain + cand

    # 2) 即时更正对
    if rules.get("drop_zero_pairs", True):
        used: set[int] = set()
        for i, a in enumerate(keep):
            if i in used or a.amount == 0:
                continue
            for j in range(i + 1, len(keep)):
                b = keep[j]
                if j in used or b.amount == 0:
                    continue
                if a.date != b.date or abs(a.amount + b.amount) > 0.005:
                    continue
                if a.contract != b.contract:
                    continue
                if not (a.is_reversal or b.is_reversal):
                    continue
                # 同凭证内的一正一负是「红冲+重开」的一次性动作（业务实质），保留；
                # 跨凭证同日同额的才是系统更正（无业务实质），剔除。
                if a.voucher == b.voucher:
                    continue
                used.update((i, j))
                dropped.extend([a, b])
                break
        keep = [e for i, e in enumerate(keep) if i not in used]

    # 3.4) 清账凭证（AB/DA/DZ）净额为 0 整张剔除
    if rules.get("drop_clearing_vouchers", True):
        keep, gone = drop_clearing_vouchers(keep)
        dropped.extend(gone)

    # 3.5) 无摘要且净额为 0 的清账凭证组
    if rules.get("drop_empty_zero_groups", True):
        keep, gone = drop_empty_zero_groups(keep)
        dropped.extend(gone)

    # 3.55) 「收款→后期调整」跨日红冲对
    if rules.get("drop_adjust_pairs", True):
        keep = drop_adjust_pairs(keep, dropped)

    # 3.6) 提前开票的税额调整对（净额 0）
    if rules.get("drop_tax_adjust_pairs", True):
        keep = drop_tax_adjust_pairs(keep, dropped)

    # 4) 「提前开票调整行剔除」与「税额还原票面」必须成对生效，否则一并不做
    cfg = rules.get("restore_tax_only") or {}
    pats = [re.compile(p) for p in (rules.get("drop_text_match") or [])]
    adj = [e for e in keep if any(p.search(e.text) for p in pats)]
    adj_sum = round(sum(e.amount for e in adj), 2)

    if cfg.get("enabled"):
        rate = float(cfg.get("vat_rate", DEFAULT_VAT))
        kws = cfg.get("keyword_any") or ["只确认税金应收"]
        factor = (1 + rate) / rate
        pending = []
        delta = 0.0
        for e in keep:
            if e.category != "AR" or e.amount <= 0:
                continue
            if not any(k in e.text for k in kws):
                continue
            full = round(e.amount * factor)
            pending.append((e, e.amount, e.text, full))
            delta = round(delta + (full - e.amount), 2)

        applied = False
        if pending and abs(delta - adj_sum) <= 0.01:
            for e, _old, old_text, full in pending:
                e.amount = float(full)
                e.text = _clean_text(old_text)
            stats["restore_delta"] = delta
            stats["restored"] = len(pending)
            stats["dropped_adjust"] = adj_sum
            applied = True
        elif pending:
            stats["restore_skipped"] = {"candidates": len(pending), "delta": delta, "adjust": adj_sum}

        if applied and adj:
            ids = {id(e) for e in adj}
            keep = [e for e in keep if id(e) not in ids]
            dropped.extend(adj)

    return keep, dropped, stats


def vtype_hint(stats: dict) -> str | None:
    """单边内部凭证被保留时的提示（说明对手科目未纳入统计范围）。"""
    vk = stats.get("vtype_kept")
    if not vk:
        return None
    return (
        f"{vk['n']} 条内部重分类凭证净额 {vk['net']:,.2f}（非零，对手科目未纳入应收/预收范围），"
        f"已保留以保证账面一致"
    )


def check_pair(stats: dict, tol: float = 0.01) -> str | None:
    """还原增额应与被剔除的调整行净额相等，否则余额失真。"""
    if stats.get("restore_skipped"):
        sk = stats["restore_skipped"]
        return (
            f"检出 {sk['candidates']} 行「只确认税金」发票（还原增额 {sk['delta']:,.2f}），"
            f"但无等额调整行（{sk['adjust']:,.2f}），已按会计口径列示，需人工确认"
        )
    if not stats.get("restored"):
        return None
    # 剔除行让借方净减少 dropped_adjust，还原让借方净增加 restore_delta，两者应相等
    delta = round(stats["restore_delta"] - stats["dropped_adjust"], 2)
    if abs(delta) > tol:
        return (
            f"票面还原增额 {stats['restore_delta']:,.2f} 与剔除调整行净额 "
            f"{stats['dropped_adjust']:,.2f} 不平（差 {delta:,.2f}），余额可能失真"
        )
    return None
