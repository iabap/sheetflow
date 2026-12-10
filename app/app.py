# -*- coding: utf-8 -*-
"""询证函生成器 · 桌面启动入口。

双击运行（或 python app.py），自动打开浏览器。
"""
from __future__ import annotations

import os
import socket
import sys
import threading
import webbrowser


def pick_port(prefer: int = 8765) -> int:
    for port in (prefer, prefer + 1, prefer + 2, 0):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            try:
                s.bind(("127.0.0.1", port))
                return s.getsockname()[1]
            except OSError:
                continue
    return prefer


def main():
    # 兼容 PyInstaller：解包目录优先
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    sys.path.insert(0, base)
    from server import run

    port = pick_port()
    url = f"http://127.0.0.1:{port}"
    print("=" * 54)
    print("  客户往来询证函生成器")
    print(f"  浏览器将自动打开：{url}")
    print("  如未自动打开，请手动在浏览器访问上面的地址")
    print("  关闭此窗口即停止服务")
    print("=" * 54)
    if not os.environ.get("NO_BROWSER"):
        threading.Timer(1.2, lambda: webbrowser.open(url)).start()
    run(port)


if __name__ == "__main__":
    main()
