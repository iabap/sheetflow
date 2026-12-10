# -*- coding: utf-8 -*-
"""通用工具：归一化、类型转换、样式复制。"""
from __future__ import annotations

import re
from copy import copy
from datetime import datetime, date

from openpyxl.utils import get_column_letter


def norm_code(v) -> str:
    """客户/合同编码归一：数值型去小数尾，文本去空白。"""
    if v is None:
        return ""
    if isinstance(v, bool):
        return str(v)
    if isinstance(v, (int, float)):
        f = float(v)
        return str(int(f)) if f == int(f) else str(f).strip()
    s = str(v).strip()
    if re.fullmatch(r"\d+\.0+", s):
        return s.split(".")[0]
    return s


def norm_header(s: str) -> str:
    """表头归一：去空白、统一括号。"""
    if not isinstance(s, str):
        return ""
    t = s.replace("（", "(").replace("）", ")").replace(" ", "").replace("\u3000", "")
    return t.strip()


def to_float(v) -> float:
    if v is None:
        return 0.0
    if isinstance(v, (int, float)):
        return float(v)
    s = str(v).strip().replace(",", "")
    if s in ("", "-", "—", "/"):
        return 0.0
    try:
        return float(s)
    except ValueError:
        return 0.0


def to_date(v):
    if isinstance(v, datetime):
        return v
    if isinstance(v, date):
        return datetime(v.year, v.month, v.day)
    return None


def is_num(v) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def copy_row_style(src_ws, src_row: int, dst_ws, dst_row: int, max_col: int) -> None:
    """把整行样式从源行复制到目标行（openpyxl 插入行不带样式）。"""
    for c in range(1, max_col + 1):
        s = src_ws.cell(src_row, c)
        d = dst_ws.cell(dst_row, c)
        if s.has_style:
            d._style = copy(s._style)
    h = src_ws.row_dimensions[src_row].height
    if h:
        dst_ws.row_dimensions[dst_row].height = h


def col_letter(i: int) -> str:
    return get_column_letter(i)


def money(v: float) -> float:
    return round(float(v or 0), 2)
