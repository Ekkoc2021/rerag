"""Exercise the release gate on a disposable quote-* agent from the Chrome suite.

Run on the pilot. One real model trial, simulated CNY rates. Keeps the audit history.
"""
import json
import re
import ssl
import sys
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPSHandler, ProxyHandler, Request, build_opener

PRIVATE = Path("/etc/rerag/demo")
MAIN = "http://127.0.0.1:18080/api/v1"
REPLICA = "http://127.0.0.1:18082/api/v1"
BLUE = "https://127.0.0.1:18443/blue/api/v1"


def call(endpoint, body=None, *, base=MAIN, method=None, expect=200):
    file = PRIVATE / ("blue.users" if base == BLUE else "lab.users")
    users = dict(line.split("=", 1) for line in file.read_text().splitlines() if "=" in line)
    data = None if body is None else json.dumps(body).encode()
    headers = {
        "X-User-Id": "curator",
        "Authorization": "Bearer " + users["curator"],
        "Content-Type": "application/json",
    }
    request = Request(base + endpoint, data=data, method=method, headers=headers)
    client = build_opener(ProxyHandler({}), HTTPSHandler(context=ssl.create_default_context(cafile=PRIVATE / "edge.crt")))
    try:
        with client.open(request, timeout=90) as reply:
            code, payload = reply.status, json.load(reply)
            assert "no-store" in reply.headers.get("Cache-Control", "")
    except HTTPError as error:
        code, payload = error.code, None
        error.close()
    if code != expect:
        raise AssertionError(f"{endpoint}: HTTP {code}, expected {expect}")
    return payload


def run(agent):
    if not re.fullmatch(r"quote-[0-9a-f]{8}", agent):
        raise ValueError("Use a disposable quote-* agent ID from the browser suite")
    candidate = agent + "@1"
    original = call("/governance")["catalog"]
    assert original["agents"][candidate]["name"] == "资费验收助手"
    assert agent not in original["active"]
    previous = next(g for g in call("/quality")["gates"] if g["agent"] == agent)
    dataset = call("/quality/datasets/" + previous["dataset"])
    assert dataset["dataset"]["key"] == agent
    assert dataset == call("/quality/datasets/" + previous["dataset"], base=REPLICA)
    call("/quality/datasets/" + previous["dataset"], base=BLUE, expect=404)
    print("Replica reads the same dataset; blue returns 404")

    rules = {**dataset["dataset"]["rules"], "maxTokens": 1}
    key = "budget-" + uuid.uuid4().hex[:8]
    data = call("/quality/datasets", {
        "key": key, "name": "限额拦截演练 · 模拟单价", "rules": rules, "previous": 0,
        "cases": [next(item for item in dataset["cases"] if item["id"] == "B01")],
    })
    gate = call("/quality/gates", {
        "agent": agent, "dataset": data["id"], "reason": "验收超出 Token 上限时的发布阻止",
        "previous": previous["revision"],
    }, method="PUT")

    try:
        spec = {
            "dataset": data["id"], "candidate": candidate, "requestId": str(uuid.uuid4()),
            "rates": {"deepseek-flash": {"input": 1, "output": 2}},
        }
        with ThreadPoolExecutor(max_workers=2) as executor:
            jobs = list(executor.map(lambda base: call("/quality/runs", spec, base=base), [MAIN, REPLICA]))
        assert jobs[0]["id"] == jobs[1]["id"]
        print("Concurrent start returned one ID", jobs[0]["id"])
        path = "/quality/runs/" + jobs[0]["id"]
        call(path, base=BLUE, expect=404)
        for _ in range(60):
            report = call(path, base=REPLICA)
            if report["run"]["status"] not in ("RUNNING", "QUEUED"):
                break
            time.sleep(3)
        assert report["run"]["status"] == "COMPLETE"
        assert len(report["results"]) == 1
        summary = report["run"]["summary"]
        metrics = summary["candidate"]
        assert "Token 用量超限" in summary["blockers"]
        usage = metrics["usage"]["deepseek-flash"]
        expected = Decimal(usage["input"] + 2 * usage["output"]) / 1_000_000
        assert Decimal(str(metrics["cost"])) == expected
        print("Synthetic price check", usage, expected, "blockers", summary["blockers"])
        call("/governance/publish", {
            "ref": candidate, "revision": call("/governance")["revision"],
        }, base=REPLICA, expect=412)
        print("Release prevented by the server (412)")
    finally:
        registry = call("/governance")
        if registry["catalog"]["active"].get(agent) == candidate:
            call("/governance/withdraw", {"ref": candidate, "revision": registry["revision"]})
        call("/quality/gates", {
            "agent": agent, "dataset": previous["dataset"], "baseline": previous["baseline"],
            "reason": "完成限额演练，恢复原验收题集", "previous": gate["revision"],
        }, method="PUT")
        print("Original gate restored")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Checks require assertions")
    run(sys.argv[1])
