# -*- coding: utf-8 -*-
"""母版渲染：把 CustomerPackage 写进 xlsx 母版，输出成品询证函。

关键处理：
- 设备报表：按合同数动态增行（母版只预置 2 行），重写表头日期与合计公式
- 往来明细：按合同分块重建，块内滚动余额公式重算，取代母版固定的 22+2 行结构
- 所有行样式从母版模板行复制（openpyxl 插行不带样式）
"""
from __future__ import annotations

import os
import shutil
from datetime import datetime

import openpyxl

from ..util import copy_row_style, money


def _d(v) -> datetime | None:
    return v if isinstance(v, datetime) else None


def _fmt_ymd(dt: datetime) -> str:
    return f"{dt.year}.{dt.month:02d}.{dt.day:02d}"


class Renderer:
    def __init__(self, master: str, mapping: dict):
        self.master = master
        self.m = mapping

    def render(self, pkg, out_path: str, letter_no: str, cutoff: datetime, project: str = "整机") -> str:
        wb = openpyxl.load_workbook(self.master)

        self._fill_letter(wb, pkg, letter_no, cutoff, project)
        self._fill_equipment(wb, pkg, cutoff)
        self._fill_ledger(wb, pkg, cutoff)

        os.makedirs(os.path.dirname(out_path), exist_ok=True)
        wb.save(out_path)
        return out_path

    # ---------------- 询证函 ----------------
    def _fill_letter(self, wb, pkg, letter_no: str, cutoff: datetime, project: str):
        ws = wb[self.m["letter_sheet"]]
        a = self.m["letter"]
        ws[a["customer_name"]] = pkg.name
        ws[a["cutoff_date"]] = cutoff
        ws[a["cutoff_date"]].number_format = a.get("date_format", "yyyy-mm-dd")
        ws[a["letter_no"]] = f"  发函编号：{letter_no}"
        ws[a["amt_shipped"]] = money(pkg.amt_shipped)
        ws[a["amt_unshipped"]] = money(pkg.amt_unshipped)
        if project and a.get("project_cell"):
            ws[a["project_cell"]] = project

    # ---------------- 设备报表 ----------------
    def _fill_equipment(self, wb, pkg, cutoff: datetime):
        cfg = self.m["equipment"]
        ws = wb[self.m["equipment_sheet"]]
        cols = cfg["cols"]
        start = cfg["detail_start"]
        contracts = pkg.contracts
        n = len(contracts)

        if cfg.get("header_date_cell"):
            ws[cfg["header_date_cell"]] = cfg["header_date_tpl"].format(ymd=_fmt_ymd(cutoff))

        total_row_src = cfg["total_cell"][1:]  # B10 -> "10"
        total_row = int(total_row_src)

        # 母版预置 2 行明细，多于 2 个合同时插行（合计行随之下移）
        if n > 2:
            ws.insert_rows(total_row, n - 2)
            for i in range(n - 2):
                copy_row_style(ws, start, ws, total_row + i, 8)
            total_row = total_row + n - 2
        last = start + n - 1 if n else start
        total_row = max(total_row, last + 1)

        c_amt, c_rcv = cols["amount"], cols["received"]
        c_bal, c_inv, c_uni = cols["balance"], cols["invoiced"], cols["uninvoiced"]
        for i, c in enumerate(contracts):
            r = start + i
            ws[f"{cols['contract']}{r}"] = c.contract_no
            ws[f"{cols['model']}{r}"] = c.model
            ws[f"{c_amt}{r}"] = money(c.amount)
            ws[f"{c_rcv}{r}"] = money(c.received)
            # 应收余额 = 合同总价 − 累计收款（公式，与底稿「应收账款余额」口径一致）
            ws[f"{c_bal}{r}"] = f"={c_amt}{r}-{c_rcv}{r}"
            ws[f"{c_inv}{r}"] = money(c.invoiced)
            # 未开发票 = 合同总价 − 累计开票
            ws[f"{c_uni}{r}"] = f"={c_amt}{r}-{c_inv}{r}"

        # 清空多余预置行（母版 8/9 两行）
        for r in range(last + 1, total_row):
            for col in cols.values():
                ws[f"{col}{r}"] = None

        ws[f"B{total_row}"] = "合计："
        for key in ("amount", "received", "balance", "invoiced", "uninvoiced"):
            col = cols[key]
            if not contracts:
                ws[f"{col}{total_row}"] = 0
                continue
            ws[f"{col}{total_row}"] = f"=SUM({col}{start}:{col}{last})"

    def _fallback_text(self, e) -> str:
        """明细账原文为空时按「凭证类型|科目类别」生成可读摘要。"""
        tbl = self.m["ledger"].get("text_fallback") or {}
        key = f"{str(e.vtype).upper()}|{e.category}"
        tpl = tbl.get(key) or tbl.get("default") or "凭证{vtype}"
        return str(tpl).format(vtype=e.vtype or "", category=e.category)

    # ---------------- 往来明细 ----------------
    def _fill_ledger(self, wb, pkg, cutoff: datetime):
        cfg = self.m["ledger"]
        ws = wb[self.m["ledger_sheet"]]
        cols = cfg["cols"]
        start = cfg["detail_start"]
        end = cfg["end_row"]           # 母版最后一行（合计行）
        capacity = end - start + 1

        # 模板行样式取样：明细行=start，小计行=倒数第5行，合计行=end
        style_detail = start
        style_sub = end - 4
        style_total = end

        blocks = pkg.blocks
        need = sum(len(b.entries) for b in blocks) + len(blocks) + 1

        if need > capacity:
            extra = need - capacity
            ws.insert_rows(end, extra)
            style_total = end + extra
            style_sub = style_sub  # 小计行样式仍在原位置之前

        # 清空内容区（保留样式）
        clear_to = max(end + max(0, need - capacity), end)
        for r in range(start, clear_to + 1):
            for col in cols.values():
                ws[f"{col}{r}"] = None

        r = start
        sub_rows: list[int] = []
        for b in blocks:
            first = r
            for i, e in enumerate(b.entries):
                ws[f"{cols['date']}{r}"] = e.date
                ws[f"{cols['date']}{r}"].number_format = "yyyy/m/d"
                ws[f"{cols['text']}{r}"] = e.text.strip() or self._fallback_text(e)
                ws[f"{cols['debit']}{r}"] = money(e.debit) if e.debit else None
                ws[f"{cols['credit']}{r}"] = money(e.credit) if e.credit else None
                ws[f"{cols['balance']}{r}"] = f"=C{r}-D{r}" if i == 0 else f"=E{r - 1}+C{r}-D{r}"
                note = ""
                for kw, label in (cfg.get("note_from_text") or {}).items():
                    if kw in e.text:
                        note = label
                        break
                if note:
                    ws[f"{cols['note']}{r}"] = note
                if r != start:
                    copy_row_style(ws, style_detail, ws, r, 8)
                r += 1

            # 小计行
            ws[f"B{r}"] = cfg["subtotal_text"].format(contract=b.contract)
            ws[f"C{r}"] = f"=SUM(C{first}:C{r - 1})" if r > first else 0
            ws[f"D{r}"] = f"=SUM(D{first}:D{r - 1})" if r > first else 0
            ws[f"E{r}"] = f"=C{r}-D{r}"
            if r != style_sub:
                copy_row_style(ws, style_sub, ws, r, 8)
            sub_rows.append(r)
            r += 1

        # 合计行
        ws[f"B{r}"] = cfg["grand_total_text"]
        if sub_rows:
            ws[f"E{r}"] = "=" + "+".join(f"E{s}" for s in sub_rows)
        else:
            ws[f"E{r}"] = 0
        if r != style_total:
            copy_row_style(ws, style_total, ws, r, 8)
        return r
