"""Run inside the analysis container using docker compose exec -T analysis python -IB - < analysis/smoke.py."""
import json
import socket


def route(repeated, stalled):
    with socket.socket(socket.AF_UNIX) as client:
        client.settimeout(5)
        client.connect("/run/analysis/probe.sock")
        client.sendall(f"ROUTE {repeated} {stalled}".encode())
        client.shutdown(socket.SHUT_WR)
        return json.loads(client.makefile("rb").read())["action"]


assert route(1, 1) == "continue"
assert route(3, 3) == "switch"
assert route(1, 5) == "pause"


def run(code, rows=None):
    data = {"tables": {"S1": {"fields": ["客户", "金额"],
                              "rows": rows or [["甲", "10.25"], ["乙", "1"], ["甲", "20.50"]]}},
            "code": code}
    with socket.socket(socket.AF_UNIX) as client:
        client.settimeout(15)
        client.connect("/run/analysis/probe.sock")
        client.sendall(json.dumps(data).encode())
        client.shutdown(socket.SHUT_WR)
        return json.loads(client.makefile("rb").read())


def expect(code, value):
    reply = run(code)
    assert reply.get("value") == value, reply


expect("result=sum(Decimal(x) for x in S1.loc[S1['客户']=='甲','金额'])", "30.75")
expect("result=pd.to_numeric(S1['金额']).sum()", "31.75")
expect("result=S1.groupby('客户').size().max()", "2")
large = [["甲", "100.00"]] * 11 + [["乙", "55"]] * 25419
assert run("result=sum(Decimal(x) for x in S1.loc[S1['客户']=='甲','金额'])", large) == {"value": "1100.00"}
assert run("result=S1['缺失列'].sum()") == {"error":"KeyError","line":1}
for invalid in ["result=open('/etc/hostname').read()", "result='private text'",
                "import socket; socket.socket(); result=1", "while True: pass"]:
    reply = run(invalid)
    assert "error" in reply and "value" not in reply, reply
expect("result=len(S1)", "3")
print("analysis checks passed")
