# -*- coding: utf-8 -*-
"""询证函生成器 · 本地 Web 服务（标准库实现，无第三方 Web 框架）。

接口：
    GET  /                      单页界面
    POST /api/generate          {ar_b64, ledger_b64, cutoff, do_recalc} -> {task_id}
    GET  /api/progress?t=<id>   轮询进度
    GET  /api/result?t=<id>     结果明细
    GET  /api/download?t=<id>   下载 zip
"""
from __future__ import annotations

import base64
import io
import json
import os
import shutil
import sys
import tempfile
import threading
import time
import traceback
import uuid
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, urlparse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from xzf.engine import assemble                      # noqa: E402
from xzf.engine.render import Renderer               # noqa: E402
from xzf.parsers import ar_import, ledger            # noqa: E402


def res_path(*parts: str) -> str:
    """资源路径：兼容 PyInstaller 解包目录。"""
    base = getattr(sys, "_MEIPASS", HERE)
    return os.path.join(base, *parts)


def load_cfg():
    import yaml

    with open(res_path("xzf", "config", "mapping.yaml"), encoding="utf-8") as f:
        mapping = yaml.safe_load(f)
    with open(res_path("xzf", "config", "constants.yaml"), encoding="utf-8") as f:
        const = yaml.safe_load(f)
    for cand in ("assets/master.xlsx", "template/master.xlsx"):
        p = res_path(cand)
        if os.path.exists(p):
            mapping["template"] = p
            break
    return mapping, const


TASKS: dict[str, dict] = {}
LOCK = threading.Lock()


def _set(tid: str, **kw):
    with LOCK:
        TASKS.setdefault(tid, {}).update(kw)


def _log(tid: str, msg: str, pct: int | None = None):
    with LOCK:
        t = TASKS.setdefault(tid, {"logs": []})
        t["logs"].append(msg)
        t["message"] = msg
        if pct is not None:
            t["pct"] = pct


def _recalc_files(paths: list[str], tid: str) -> str:
    """用 Excel 重算公式。无 Excel 或打包环境异常时返回提示，不影响出函。"""
    try:
        import win32com.client as win32
    except Exception:
        return "未检测到 Excel 支持，已跳过公式重算（用 Excel 打开时会自动计算）"

    done = 0
    try:
        for i in range(0, len(paths), 10):
            app = win32.gencache.EnsureDispatch("Excel.Application")
            app.Visible = False
            app.DisplayAlerts = False
            try:
                for p in paths[i:i + 10]:
                    wb = None
                    try:
                        wb = app.Workbooks.Open(os.path.abspath(p))
                        if wb is not None:
                            app.CalculateFullRebuild()
                            wb.Save()
                            done += 1
                    finally:
                        if wb is not None:
                            try:
                                wb.Close(SaveChanges=False)
                            except Exception:
                                pass
            finally:
                try:
                    app.Quit()
                except Exception:
                    pass
            _log(tid, f"公式重算 {done}/{len(paths)}", 70 + int(20 * done / max(1, len(paths))))
    except Exception as e:
        return f"公式重算中断（{type(e).__name__}），已生成但部分公式无缓存值"
    return f"公式重算完成 {done}/{len(paths)}"


def run_job(tid: str, ar_bytes: bytes, lg_bytes: bytes, cutoff: str, do_recalc: bool):
    workdir = tempfile.mkdtemp(prefix="xzf_")
    try:
        mapping, const = load_cfg()
        ar_path = os.path.join(workdir, "应收账款余额导入底稿.xlsx")
        lg_path = os.path.join(workdir, "fbl5n明细账.xlsx")
        with open(ar_path, "wb") as f:
            f.write(ar_bytes)
        with open(lg_path, "wb") as f:
            f.write(lg_bytes)

        _log(tid, "读取应收账款余额导入底稿…", 8)
        ar = ar_import.load(ar_path)
        _log(tid, f"底稿 {len(ar.rows)} 个合同行 / {len(ar.groups)} 个询证函编号", 20)

        _log(tid, "读取 FBL5N 明细账…", 26)
        lg = ledger.load(lg_path, const)
        _log(tid, f"明细账 {len(lg.entries)} 行", 38)

        letters = assemble.build_all(ar)
        sap_count: dict[str, int] = {}
        for lt in letters:
            sap_count[lt.sap] = sap_count.get(lt.sap, 0) + 1

        from datetime import datetime

        cut = datetime.strptime(cutoff, "%Y-%m-%d")
        outdir = os.path.join(workdir, "询证函")
        os.makedirs(outdir, exist_ok=True)
        renderer = Renderer(mapping["template"], mapping)
        prefix = const["letter_no"]["prefix"]

        rows, paths = [], []
        total = len(letters)
        for i, lt in enumerate(letters, 1):
            lt.blocks = assemble.build_blocks(
                lt.sap, [c.contract_no for c in lt.contracts], lg, const,
                include_all=(sap_count.get(lt.sap, 1) == 1),
            )
            lt.ledger_total = round(sum(b.net for b in lt.blocks), 2)
            letter_no = f"{prefix}-{cut.year}-{lt.no:02d}"
            fname = f"{lt.no:02d} {lt.customer}-询证函.xlsx".replace("/", "_").replace("\\", "_")
            if lt.ok:
                p = renderer.render(lt, os.path.join(outdir, fname), letter_no, cut)
                paths.append(p)
                status = "OK"
            else:
                fname, status = "", "阻断"
            rows.append({
                "编号": lt.no, "发函编号": letter_no, "客户": lt.customer, "销区": lt.zone,
                "合同数": len(lt.contracts), "已发货": lt.amt_shipped, "未发货": lt.amt_unshipped,
                "函面合计": lt.total, "明细行数": sum(len(b.entries) for b in lt.blocks),
                "往来明细净额": lt.ledger_total, "状态": status,
                "异常": "；".join(lt.alerts), "文件": fname,
            })
            _log(tid, f"生成 {i}/{total}：{lt.customer}", 40 + int(28 * i / max(1, total)))

        recalc_msg = ""
        if do_recalc and paths:
            _log(tid, "调用 Excel 重算公式…", 70)
            recalc_msg = _recalc_files(paths, tid)

        # 台账（同工作表精简版）
        ledger_xlsx = _make_summary(workdir, rows, ar, recalc_msg)

        zip_path = os.path.join(workdir, "询证函_打包.zip")
        with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as z:
            for p in paths:
                z.write(p, os.path.join("询证函", os.path.basename(p)))
            z.write(ledger_xlsx, os.path.basename(ledger_xlsx))

        total_amt = sum(r["函面合计"] for r in rows)
        summary = {
            "count": len([r for r in rows if r["状态"] == "OK"]),
            "total_letters": total,
            "amount": total_amt,
            "ar_total": ar.total_balance,
            "unshipped_count": len([r for r in rows if abs(r["未发货"]) > 0.01]),
            "unshipped_amount": sum(r["未发货"] for r in rows),
            "recalc": recalc_msg,
            "warnings": ar.warnings,
        }
        _set(tid, done=True, pct=100, message="完成", rows=rows, summary=summary,
             zip_path=zip_path, workdir=workdir)
    except Exception as e:
        _set(tid, done=True, error=f"{type(e).__name__}: {e}",
             detail=traceback.format_exc(), pct=100, message="失败")
    finally:
        pass


def _make_summary(workdir: str, rows: list[dict], ar, recalc_msg: str) -> str:
    import openpyxl
    from openpyxl.styles import Alignment, Border, Font, PatternFill, Side
    from openpyxl.utils import get_column_letter

    HDR = PatternFill("solid", fgColor="1F4E79")
    HF = Font(color="FFFFFF", bold=True, size=10)
    THIN = Side(style="thin", color="BFBFBF")
    BD = Border(left=THIN, right=THIN, top=THIN, bottom=THIN)

    wb = openpyxl.Workbook()
    ws = wb.active
    ws.title = "发函台账"
    heads = ["编号", "发函编号", "客户名称", "销区", "合同数", "已发货", "未发货", "函面合计", "往来明细净额", "状态", "文件"]
    ws.append(heads)
    for r in rows:
        ws.append([r["编号"], r["发函编号"], r["客户"], r["销区"], r["合同数"], r["已发货"],
                   r["未发货"], r["函面合计"], r["往来明细净额"], r["状态"], r["文件"]])
    ws.append(["合计", "", f"{len(rows)} 封", "", "", sum(r["已发货"] for r in rows),
               sum(r["未发货"] for r in rows), sum(r["函面合计"] for r in rows), "", "", ""])
    for c in range(1, len(heads) + 1):
        cell = ws.cell(1, c)
        cell.fill, cell.font, cell.border = HDR, HF, BD
        cell.alignment = Alignment(horizontal="center", vertical="center")
    for row in ws.iter_rows(min_row=2, max_row=ws.max_row):
        for c in row:
            c.border = BD
            if c.column in (6, 7, 8, 9):
                c.number_format = "#,##0.00"
    for i, w in enumerate([6, 15, 34, 12, 7, 16, 15, 16, 16, 8, 40], 1):
        ws.column_dimensions[get_column_letter(i)].width = w
    ws.freeze_panes = "C2"

    ws2 = wb.create_sheet("口径说明", 0)
    rows2 = [
        ("金额来源", "应收账款余额导入底稿（元）"),
        ("函面合计", "F14 = F10 已发货 + F12 未发货 = 设备报表 E 列合计"),
        ("设备报表 E 列", "公式 = 合同总价 − 累计收款"),
        ("已发/未发货判定", "底稿「车间发货日期」为空 = 未发货"),
        ("往来明细", "FBL5N 流水，独立列示，金额允许与函面不一致"),
        ("出函单位", "询证函编号（同一客户可拆多封）"),
        ("公式重算", recalc_msg or "未执行"),
        ("底稿校验", "；".join(ar.warnings) or "合同金额 − 收款合计 = 应收账款余额，全部行通过"),
    ]
    ws2.append(["项目", "口径"])
    for k, v in rows2:
        ws2.append([k, v])
    for c in (1, 2):
        cell = ws2.cell(1, c)
        cell.fill, cell.font, cell.border = HDR, HF, BD
    for row in ws2.iter_rows(min_row=2, max_row=ws2.max_row):
        row[0].font = Font(bold=True)
        for c in row:
            c.border = BD
            c.alignment = Alignment(wrap_text=True, vertical="top")
    ws2.column_dimensions["A"].width = 22
    ws2.column_dimensions["B"].width = 76

    p = os.path.join(workdir, "发函台账.xlsx")
    wb.save(p)
    return p


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    # ---------- 静态 ----------
    def _send(self, code=200, body: bytes = b"", ctype="application/json; charset=utf-8", extra=None):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if body:
            self.wfile.write(body)

    def _json(self, obj, code=200):
        self._send(code, json.dumps(obj, ensure_ascii=False).encode("utf-8"))

    def do_GET(self):
        u = urlparse(self.path)
        q = parse_qs(u.query)
        if u.path in ("/", "/index.html"):
            p = res_path("static", "index.html")
            with open(p, "rb") as f:
                self._send(200, f.read(), "text/html; charset=utf-8")
            return
        if u.path.startswith("/static/"):
            name = os.path.basename(u.path)
            p = res_path("static", name)
            if os.path.exists(p):
                ctype = "text/css" if name.endswith(".css") else "application/javascript"
                with open(p, "rb") as f:
                    self._send(200, f.read(), f"{ctype}; charset=utf-8")
                return
            self._send(404)
            return
        if u.path == "/api/progress":
            tid = (q.get("t") or [""])[0]
            with LOCK:
                t = TASKS.get(tid, {})
                body = {"done": t.get("done", False), "pct": t.get("pct", 0),
                        "message": t.get("message", ""), "logs": t.get("logs", []),
                        "error": t.get("error", "")}
            self._json(body)
            return
        if u.path == "/api/result":
            tid = (q.get("t") or [""])[0]
            with LOCK:
                t = TASKS.get(tid, {})
                body = {"rows": t.get("rows", []), "summary": t.get("summary", {}),
                        "error": t.get("error", "")}
            self._json(body)
            return
        if u.path == "/api/download":
            tid = (q.get("t") or [""])[0]
            with LOCK:
                t = TASKS.get(tid, {})
            zp = t.get("zip_path")
            if not zp or not os.path.exists(zp):
                self._send(404)
                return
            with open(zp, "rb") as f:
                data = f.read()
            fn = quote("询证函.zip")
            self._send(200, data, "application/zip",
                       {"Content-Disposition": f"attachment; filename*=UTF-8''{fn}"})
            return
        self._send(404)

    def do_POST(self):
        u = urlparse(self.path)
        if u.path != "/api/generate":
            self._send(404)
            return
        try:
            n = int(self.headers.get("Content-Length", "0"))
            payload = json.loads(self.rfile.read(n) or b"{}")
            ar_b64 = payload.get("ar_b64", "")
            lg_b64 = payload.get("ledger_b64", "")
            cutoff = payload.get("cutoff") or "2026-10-31"
            do_recalc = bool(payload.get("do_recalc", True))
            if not ar_b64 or not lg_b64:
                self._json({"error": "请同时上传导入底稿与 FBL5N 明细账"}, 400)
                return
            tid = uuid.uuid4().hex[:12]
            TASKS[tid] = {"done": False, "pct": 2, "message": "任务已创建", "logs": []}
            threading.Thread(
                target=run_job,
                args=(tid, base64.b64decode(ar_b64), base64.b64decode(lg_b64), cutoff, do_recalc),
                daemon=True,
            ).start()
            self._json({"task_id": tid})
        except Exception as e:
            self._json({"error": f"{type(e).__name__}: {e}"}, 500)


def run(port: int = 8765):
    srv = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    print(f"询证函生成器已启动：http://127.0.0.1:{port}")
    print("关闭此窗口即停止服务。")
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        srv.server_close()
