# -*- coding: utf-8 -*-
"""询证函生成器 CLI（新流程：以「应收账款余额导入底稿」为唯一金额来源）。

    python -m xzf.cli list                         # 列出底稿客户与金额
    python -m xzf.cli generate --only 3            # 按询证函编号出单个
    python -m xzf.cli generate                     # 全量
    python -m xzf.cli verify

口径：
- 金额、已发/未发货拆分全部来自导入底稿（元）
- 往来明细来自 FBL5N，独立列示，不与底稿金额做对平校验
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
from datetime import datetime

import openpyxl
import yaml

from .engine import assemble
from .engine.render import Renderer
from .parsers import ar_import, ledger

HERE = os.path.dirname(os.path.abspath(__file__))   # 代码所在目录
ROOT = os.path.dirname(HERE)                        # 代码根（项目根 / skill 的 scripts）
WORK = os.getcwd()                                  # 数据与输出目录：跟随当前工作区

IMPORT_PAT = re.compile(r".*应收账款.*(导入|底稿).*\.xlsx$", re.I)
LEDGER_PAT = re.compile(r".*明细账.*\.xlsx$", re.I)
OLD_AR_PAT = re.compile(r".*应收.*余额.*\.xlsx$", re.I)


def load_cfg():
    with open(os.path.join(HERE, "config", "mapping.yaml"), encoding="utf-8") as f:
        mapping = yaml.safe_load(f)
    with open(os.path.join(HERE, "config", "constants.yaml"), encoding="utf-8") as f:
        const = yaml.safe_load(f)
    # 母版回退链：项目内 template/ → skill 的 assets/
    for cand in (mapping.get("template", ""), "template/master.xlsx", "../assets/master.xlsx", "assets/master.xlsx"):
        if not cand:
            continue
        p = os.path.abspath(os.path.join(ROOT, cand))
        if os.path.exists(p):
            mapping["template"] = p
            break
    return mapping, const


def _pick(pattern, explicit=None, prefer=None):
    if explicit:
        return os.path.abspath(explicit)
    hits = [f for f in os.listdir(WORK) if pattern.match(f) and not f.startswith("~$")]
    if not hits:
        return None
    hits.sort(key=lambda f: (prefer in f.lower() if prefer else False, os.path.getsize(os.path.join(WORK, f))), reverse=True)
    return os.path.join(WORK, hits[0])


def safe_name(s: str) -> str:
    return re.sub(r'[\\/:*?"<>|]+', "", s).strip()[:60]


def _model_map():
    """从旧余额表取「合同号→型号」映射，同时返回在册合同清单（往来明细列示白名单）。"""
    path = _pick(OLD_AR_PAT)
    if not path:
        return {}, set(), None
    try:
        wb = openpyxl.load_workbook(path, data_only=True)
        ws = wb["科达机电国内应收"] if "科达机电国内应收" in wb.sheetnames else wb.worksheets[1]
        out, book = {}, set()
        for r in range(3, 200):
            cn = ws.cell(r, 5).value
            model = ws.cell(r, 8).value
            if cn:
                book.add(str(cn).strip())
                if model:
                    out.setdefault(str(cn).strip(), str(model).strip())
        return out, book, path
    except Exception:
        return {}, set(), None


def cmd_list(args, mapping, const):
    ar = ar_import.load(_pick(IMPORT_PAT, args.ar))
    print(f"底稿: {os.path.basename(ar.path)} | 合同行 {len(ar.rows)} | 询证函 {len(ar.groups)} 封 | 余额合计 {ar.total_balance:,.2f} 元")
    for w in ar.warnings:
        print("  [警告]", w)
    print(f"\n{'编号':<5}{'SAP':<9}{'客户':<28}{'合同':>4}{'已发货':>15}{'未发货':>14}{'合计':>15}")
    for lt in assemble.build_all(ar):
        print(f"{lt.no:<5}{lt.sap:<9}{lt.customer[:24]:<28}{len(lt.contracts):>4}"
              f"{lt.amt_shipped:>15,.2f}{lt.amt_unshipped:>14,.2f}{lt.total:>15,.2f}")


def _load_all(args, const):
    ar = ar_import.load(_pick(IMPORT_PAT, args.ar))
    lg = ledger.load(_pick(LEDGER_PAT, args.ledger, prefer="fbl5n"), const)
    models, book_contracts, old_path = _model_map()
    letters = assemble.build_all(ar)
    sap_count: dict[str, int] = {}
    for lt in letters:
        sap_count[lt.sap] = sap_count.get(lt.sap, 0) + 1
    for lt in letters:
        # 该客户只出一封函时，往来明细列全部流水；拆多封时按本函合同过滤
        lt.blocks = assemble.build_blocks(lt.sap, [c.contract_no for c in lt.contracts], lg, const,
                                          include_all=(sap_count.get(lt.sap, 1) == 1),
                                          whitelist=book_contracts)
        lt.ledger_total = round(sum(b.net for b in lt.blocks), 2)
        for c in lt.contracts:
            if not c.model:
                c.model = models.get(c.contract_no, "")
        if not lt.blocks:
            lt.warnings.append("FBL5N 中无该客户流水，往来明细为空")
    return ar, lg, letters, old_path


def cmd_generate(args, mapping, const):
    ar, lg, letters, old_path = _load_all(args, const)
    cutoff = datetime.strptime(args.cutoff, "%Y-%m-%d") if args.cutoff else None
    if cutoff is None:
        sys.exit("请用 --cutoff YYYY-MM-DD 指定截止日期")
    month_tag = cutoff.strftime("%Y-%m")
    outdir = os.path.join(args.outdir or os.path.join(WORK, "output", month_tag), "询证函")
    renderer = Renderer(mapping["template"], mapping)
    prefix = const["letter_no"]["prefix"]
    year = cutoff.year

    if args.only:
        wanted = {int(x) for x in str(args.only).replace(",", " ").split()}
        letters = [lt for lt in letters if lt.no in wanted]

    report, made = [], 0
    for lt in letters:
        letter_no = f"{prefix}-{year}-{lt.no:02d}"
        if lt.ok:
            fn = f"{lt.no:02d} {safe_name(lt.customer)}-询证函.xlsx"
            path = renderer.render(lt, os.path.join(outdir, fn), letter_no, cutoff)
            made += 1
            status = "OK"
        else:
            path, status = "", "阻断"
        report.append({
            "编号": lt.no, "发函编号": letter_no, "SAP代码": lt.sap, "客户名称": lt.customer,
            "销区": lt.zone, "合同数": len(lt.contracts),
            "已发货": lt.amt_shipped, "未发货": lt.amt_unshipped, "函面合计": lt.total,
            "明细行数": sum(len(b.entries) for b in lt.blocks),
            "往来明细净额": lt.ledger_total,
            "状态": status,
            "异常": "；".join(lt.alerts),
            "提示": "；".join(lt.warnings),
            "文件": os.path.basename(path) if path else "",
        })

    base = args.outdir or os.path.join(WORK, "output", month_tag)
    os.makedirs(base, exist_ok=True)
    rp = os.path.join(base, "校验报告.json")
    with open(rp, "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=1)

    print(f"生成 {made}/{len(letters)} 封 -> {outdir}")
    print(f"金额合计 {sum(r['函面合计'] for r in report):,.2f} 元（底稿 {ar.total_balance:,.2f}）")
    if old_path:
        print(f"型号规格补充自: {os.path.basename(old_path)}")
    for r in report:
        if r["状态"] != "OK":
            print(f"  [阻断] 编号{r['编号']} {r['客户名称']}: {r['异常']}")
    print(f"报告 -> {rp}")


def cmd_verify(args, mapping, const):
    ar, lg, letters, _ = _load_all(args, const)
    total = 0.0
    for lt in letters:
        total += lt.total
        if abs(lt.total - lt.ar_total) > 0.01:
            print(f"  [不一致] 编号{lt.no} 函面 {lt.total:,.2f} ≠ 合同余额合计 {lt.ar_total:,.2f}")
    print(f"询证函 {len(letters)} 封 | 函面合计 {total:,.2f} | 底稿合计 {ar.total_balance:,.2f} | 差 {total - ar.total_balance:,.2f}")
    unpaid = [lt for lt in letters if abs(lt.amt_unshipped) > 0.01]
    print(f"含未发货金额的函: {len(unpaid)} 封，未发货合计 {sum(lt.amt_unshipped for lt in unpaid):,.2f}")
    no_ledger = [lt for lt in letters if not lt.blocks]
    print(f"往来明细为空: {len(no_ledger)} 封" + (f"（{','.join(str(x.no) for x in no_ledger)}）" if no_ledger else ""))


def main():
    ap = argparse.ArgumentParser(prog="xzf")
    ap.add_argument("cmd", choices=["list", "generate", "verify"])
    ap.add_argument("--ar", default=None, help="应收账款余额导入底稿路径")
    ap.add_argument("--ledger", default=None, help="FBL5N 明细账路径")
    ap.add_argument("--cutoff", default="2026-10-31", help="截止日期 YYYY-MM-DD")
    ap.add_argument("--only", default=None, help="只处理指定询证函编号，逗号分隔")
    ap.add_argument("--outdir", default=None, help="输出根目录")
    args = ap.parse_args()
    mapping, const = load_cfg()
    {"list": cmd_list, "generate": cmd_generate, "verify": cmd_verify}[args.cmd](args, mapping, const)


if __name__ == "__main__":
    main()
