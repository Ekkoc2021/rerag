"""Lab only. Create ONE replay of a known passing, ungated fixture and simulate an issue on its copy."""
import json
import sys
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener
from uuid import UUID


def call(path, data=None, port=18080):
    users = Path("/etc/rerag/demo/lab.users").read_text().splitlines()
    token = dict(line.split("=", 1) for line in users if "=" in line)["curator"]
    request = Request(f"http://127.0.0.1:{port}/api/v1/quality" + path,
                      None if data is None else json.dumps(data).encode(),
                      headers={"Authorization": "Bearer " + token, "X-User-Id": "curator",
                               "Content-Type": "application/json"},
                      method="GET" if data is None else "PUT")
    with build_opener(ProxyHandler({})).open(request, timeout=10) as response:
        return json.load(response)


def wait_for(state):
    for _ in range(100):
        watch = call("/monitor", port=18082)["watch"]
        if watch["state"] == state:
            return watch
        if watch["state"] in ("BLOCKED", "OVERDUE"):
            raise RuntimeError(watch["state"])
        time.sleep(3)
    raise TimeoutError("No transition to " + state)


def check(template):
    prior = call("/monitor")["watch"]
    run = call("/runs/" + template)["run"]
    if prior["template"] or run["status"] != "COMPLETE" or run["total"] > 10 or run["summary"]["blockers"]:
        raise RuntimeError("Expected an idle scheduler and a passing small reference run")
    for gate in call("")["gates"]:
        if gate["dataset"] == run["dataset"] and gate["agent"] == run["candidate"].split("@")[0]:
            raise RuntimeError("Use a dedicated test fixture outside release gates")
    change = {"previous": prior["revision"], "template": template, "minutes": 1440}
    init = call("/monitor", change)["watch"]
    conflict = 0
    try:
        try:
            call("/monitor", change, 18082)
        except HTTPError as error:
            conflict = error.code
        if conflict != 409:
            raise RuntimeError("Replica accepted stale revision")
        copy = wait_for("PASS")["last"]
        if copy == template or not copy:
            raise RuntimeError("Expected an independent run")
        case = call("/runs/" + copy)["results"][0]["example"]
        path = "/runs/" + copy + "/reviews/" + case
        call(path, {"previous": 0, "verdict": "ISSUE", "note": "自动化演练，临时挂起新巡检副本，验证争议告警。"})
        try:
            wait_for("ALERT")
        finally:
            call(path, {"previous": 1, "verdict": "CONFIRMED",
                            "note": "自动化演练结束，移除模拟争议，不作为人工质量标注。"}, 18082)
        wait_for("PASS")
    finally:
        final = call("/monitor", {"previous": init["revision"], "template": None, "minutes": 1440})
        events = [e for e in final["history"] if e["revision"] >= init["revision"]][::-1]
        print(json.dumps({"duplicate": conflict, "history": events, "final": final["watch"]["state"]}, indent=2))
    if [e["state"] for e in events] != ["ARMED","RUNNING","PASS","ALERT","PASS","OFF"]:
        raise RuntimeError("Unexpected monitor transitions")


if __name__ == "__main__":
    check(str(UUID(sys.argv[1])))
