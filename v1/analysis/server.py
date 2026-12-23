"""Only the broker owns the local socket. Each analysis runs in a fresh process."""
import json
import os
import re
import socket
import subprocess
import tempfile

LIMIT = 24 * 1024 * 1024
PATH = "/run/analysis/probe.sock"
ERRORS = {"SyntaxError", "KeyError", "ValueError", "TypeError", "NameError",
          "ZeroDivisionError", "AttributeError", "IndexError", "PermissionError", "ModuleNotFoundError"}


def execute(body):
    if body.startswith(b"ROUTE "):
        try:
            repeated, stalled = map(int, body[6:64].split())
            return {"action": policy.invoke({"repeated": repeated, "stalled": stalled})["action"]}
        except (ValueError, KeyError):
            return {"error": "INVALID_ROUTE"}
    # A bounded regular file avoids buffering untrusted stdout in the broker.
    with tempfile.TemporaryFile() as out:
        try:
            proc = subprocess.run(["/usr/local/bin/python", "-IB", "/opt/worker.py"],
                                  input=body, stdout=out, stderr=subprocess.DEVNULL,
                                  timeout=10, close_fds=True)
        except subprocess.TimeoutExpired:
            return {"error": "TIMEOUT"}
        out.seek(0)
        raw = out.read(513)
        if proc.returncode or len(raw) > 512:
            return {"error": "LIMIT"}
        if re.fullmatch(rb"-?[0-9]{1,16}(\.[0-9]{1,8})?", raw):
            return {"value": raw.decode()}
        kind, _, line = raw.decode("ascii", "ignore").partition(":")
        return {"error": kind if kind in ERRORS else "INVALID_RESULT",
                "line": int(line) if re.fullmatch("[0-9]{1,4}", line) else 0}


def serve():
    os.umask(0o077)
    if os.path.exists(PATH):
        os.unlink(PATH)
    with socket.socket(socket.AF_UNIX) as listener:
        listener.bind(PATH)
        listener.listen(2)
        while True:
            conn, _ = listener.accept()
            with conn:
                try:
                    conn.settimeout(5)
                    with conn.makefile("rb") as stream:
                        body = stream.read(LIMIT + 1)
                    data = execute(body) if len(body) <= LIMIT else {"error": "SIZE"}
                    conn.sendall(json.dumps(data).encode())
                except OSError:
                    continue


if __name__ == "__main__":
    import runpy
    policy = runpy.run_path(os.path.join(os.path.dirname(__file__), "routing.py"))["policy"]
    serve()
