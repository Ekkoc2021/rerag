"""Run inside the lab on synthetic queries only. No user credential leaves the host."""
import json
import sys
import time
from collections import Counter
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, ProxyHandler, build_opener

base = "http://127.0.0.1:18095/api/v1/telecom/"
client = build_opener(ProxyHandler({}))


def call(body, route="compare", actor="curator"):
    users = dict(line.split("=", 1) for line in Path("/etc/rerag/demo/lab.users").read_text().splitlines()
                 if "=" in line)
    req = Request(base + route, json.dumps(body).encode(), headers={
        "X-User-Id": actor, "Authorization": "Bearer " + users[actor], "Content-Type": "application/json"})
    for attempt in range(3):
        try:
            with client.open(req, timeout=55) as f:
                return json.load(f)
        except HTTPError as exc:
            if exc.code == 429 and attempt < 2:
                time.sleep(int(exc.headers.get("Retry-After", "5")) + 1)
                continue
            return {"error": exc.code}


def cases(name):
    if name == "frozen":
        for case in json.loads(Path("frozen.json").read_text("utf8")):
            yield dict(key=case["key"], question=case["q"], scene=case["scene"], gold=case["gold"])
        return
    book = json.loads(Path(name + ".json").read_text("utf8"))
    labels = json.loads(Path(name + ".labels.json").read_text("utf8"))
    for q in book["queries"]:
        gold = labels[q["key"]]
        if not gold or not all(hit.split("-")[0] in {d["id"] for d in book["docs"][:6]} for hit in gold):
            continue
        scene = ("SHOP", "FIELD", "NETWORK")["ABCDEFGHJ".index(gold[0][0]) % 3]
        yield dict(key=q["key"], question=q["q"], scene=scene, gold=gold)


def replay(name):
    tally = Counter()
    for case in cases(name):
        report = call({key: case[key] for key in ("question", "scene")})
        if "error" in report:
            raise RuntimeError(report)
        results = {}
        for arm in report["rankings"]:
            ids = [item["id"] for item in arm["hits"]]
            results[arm["method"]] = ids
            tally[arm["method"]] += set(case["gold"]) <= set(ids)
        print(json.dumps({**case, "ranking": results, "ms": report["ms"], "version": report["version"],
                          "model": report["model"]}, ensure_ascii=False), flush=True)
    print(name, tally, file=sys.stderr)


if __name__ == "__main__":
    assert call({"scene":"SHOP","question":"月租"},"compare","learner") == {"error":403}
    assert call({"scene":"SHOP","question":" "},"search","learner") == {"error":400}
    assert "rankings" in call({"scene":"SHOP","question":"银杏卡营业厅月租多少"},"search","learner")
    replay(sys.argv[1])
