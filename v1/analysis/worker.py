"""No script runs until the syscall allowlist has been installed."""
import ctypes as c
from decimal import Decimal
import os
import resource
import sys
import json

for key, value in [(resource.RLIMIT_CORE, 0), (resource.RLIMIT_CPU, 6),
                   (resource.RLIMIT_FSIZE, 512), (resource.RLIMIT_AS, 1024**3)]:
    resource.setrlimit(key, (value, value))

import pandas as pd
import numpy as np
import numpy.rec


def restrict():
    lib = c.CDLL("libseccomp.so.2")
    lib.seccomp_init.restype = c.c_void_p
    ctx = c.c_void_p(lib.seccomp_init(0x00050001))  # deny unlisted syscalls with EPERM
    if not ctx.value:
        raise RuntimeError()
    for name in ("read write close fstat lseek brk mmap mremap munmap mprotect madvise "
                 "rt_sigaction rt_sigprocmask rt_sigreturn sigaltstack futex sched_yield "
                 "clock_gettime gettimeofday getpid gettid getrandom exit exit_group").split():
        nr = lib.seccomp_syscall_resolve_name(name.encode())
        if nr >= 0 and lib.seccomp_rule_add(ctx, 0x7fff0000, nr, 0):
            raise RuntimeError()
    if lib.seccomp_load(ctx):
        raise RuntimeError()


payload = json.load(sys.stdin)
tables = {k: pd.DataFrame(v["rows"], columns=v["fields"]) for k, v in payload["tables"].items()}
env = dict(tables, pd=pd, np=np, Decimal=Decimal)
# Preload lazy modules needed by common operations before file access is denied.
pd.to_numeric(pd.Series(["1.25"])).sum()
pd.DataFrame({"a": ["A"]}).groupby("a").size()
restrict()
try:
    exec(compile(payload["code"], "<analysis>", "exec"), env)
    result = format(Decimal(str(env["result"])), "f")
except BaseException as exc:
    line = getattr(exc, "lineno", 0)
    tb = exc.__traceback__
    while tb:
        if tb.tb_frame.f_code.co_filename == "<analysis>":
            line = tb.tb_lineno
        tb = tb.tb_next
    result = f"{type(exc).__name__}:{line}"
os.write(1, result.encode())
os._exit(0)
