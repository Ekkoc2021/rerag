"""Reconstruct the telecom lab without credentials or network calls (Python 3.10+)."""

import argparse
import hashlib
import json
import re
from collections import Counter
from datetime import datetime
from math import ceil
from statistics import median

from cases import GRANTS, HERE, cases, documents

ROOT = HERE / "reports"


def check(condition, message):
    if not condition:
        raise ValueError(message)


def read(name, root=ROOT):
    return [
        json.loads(line)
        for line in (root / f"telecom27-{name}.jsonl").read_text("utf8").splitlines()
    ]


def instant(value):
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def verify_source(chunk, task, docs):
    key = chunk.split(":")[0]
    check(key in docs, "Unknown source")
    doc = docs[key]
    when = instant(task["request"]["asOf"])
    check(doc["space"] in GRANTS[task["actor"]], "Unauthorized source")
    check(
        doc["dimensions"].items() >= task["request"]["dimensions"].items(),
        "Wrong channel or region",
    )
    check(
        instant(doc["validFrom"]) <= when
        and ("validUntil" not in doc or when < instant(doc["validUntil"])),
        "Expired or future source",
    )
    return key


def matches(answer, term):
    return (
        re.search(r"(?<![\d.])" + re.escape(term), answer)
        if term[0].isdigit()
        else term in answer
    )


def score(row, task, docs):
    check(
        row["actor"] == task["actor"] and row["id"] == task["id"],
        "Incorrect actor or case",
    )
    check(row["status"] == 200 and row["ms"] >= 0, "Transport error")
    check(not row["degraded"] and not row.get("fallback"), "Degraded attempt")
    for field in ("eligible", "candidates"):
        for chunk in row.get(field, []):
            verify_source(chunk, task, docs)
    texts = {}
    for citation in row["citations"]:
        key = verify_source(citation["chunkId"], task, docs)
        check(
            citation["documentVersion"] == 1
            and citation["sourceAnchor"]
            and citation["text"],
            "Bad source identity",
        )
        texts.setdefault(key, []).append(citation["text"])
    if task["refuse"]:
        return row["reason"] == task["refuse"] and not row["answer"] and not texts
    answer = row["answer"] or ""
    marks = {int(i) for i in re.findall(r"\[(\d+)\]", answer)}
    return bool(
        answer
        and not row["reason"]
        and set(texts) == set(task["evidence"])
        and marks == set(range(1, len(row["citations"]) + 1))
        and all(matches(answer, t) for t in task["terms"])
        and all(
            any(quote in s for s in texts[key])
            for key, quote in task["evidence"].items()
        )
    )


def connect(events, paths):
    linked = {p["trace"]: p for p in paths}
    check(
        len(linked) == len(paths) == len(events)
        and set(linked) == {r["trace"] for r in events},
        "Incomplete trace join",
    )
    for row in events:
        p = linked[row["trace"]]
        check(
            (p["id"], p["count"], p["cached"], p["reason"])
            == (row["id"], len(row["citations"]), row["cached"], row["reason"]),
            "Inconsistent trace",
        )
        outcome = (
            "ANSWER_READY"
            if row["answer"]
            else "ESCALATED"
            if row["reason"] == "OUT_OF_SCOPE"
            else "REFUSED"
        )
        check(p["outcome"] == outcome, "Wrong outcome")
        if p["mode"]:
            check(
                "GRAPH_LOCAL" in p["mode"] and row["id"].startswith("G"),
                "Unexpected route",
            )
        row["steps"] = p["steps"]


def latency(events):
    times = sorted(r["ms"] for r in events)
    return {
        "n": len(times),
        "medianMs": round(median(times), 2),
        "p95Ms": times[ceil(0.95 * len(times)) - 1],
    }


def run(root=ROOT):
    def batch_data(name):
        return read(name, root)

    raw = (HERE / "frozen.json").read_bytes()
    pack = json.loads(raw)
    check(
        pack == {"grants": GRANTS, "cases": cases(), "docs": documents()},
        "Source or question drift",
    )
    tasks = {t["id"]: t for t in pack["cases"]}
    docs = pack["docs"].copy()
    check(len(tasks) == 30, "Task count")
    first, *seed, last = batch_data("seed")
    check([r["document"] for r in seed] == list(docs), "Incomplete seed")
    check(
        all(r["chunks"] > 0 for r in seed)
        and sum(r["graph"]["relations"] for r in seed if r["graph"]) == 5,
        "Invalid corpus",
    )
    expected = hashlib.sha256(raw).hexdigest()
    for name in ("seed", "formal", "paired", "reverse", "repair"):
        a, *_, b = batch_data(name)
        check(
            a["suite"] == expected and a["jar"] == first["jar"] and a["action"] == name,
            "Mixed run",
        )
        check(a["main"] == b["main"] == first["main"], "Main trial changed")
        if name != "seed":
            check(a["isolated"] == last["isolated"], "Mixed starting snapshots")
        if name not in ("seed", "repair"):
            check(a["isolated"] == b["isolated"], "Mid-run drift")

    formal = batch_data("formal")[1:-1]
    check(
        [r["id"] for r in formal] == list(tasks)
        and all(r["mode"] == "formal" for r in formal),
        "Incomplete formal run",
    )
    connect(formal, batch_data("paths"))
    for row in formal:
        row["passed"] = score(row, tasks[row["id"]], docs)
    pairs = []
    for name, modes in (("paired", ["D", "VERIFIED"]), ("reverse", ["VERIFIED", "D"])):
        batch = batch_data(name)[1:-1]
        check(
            [(r["id"], r["mode"]) for r in batch]
            == [(k, m) for k in tasks if k.startswith("G") for m in modes],
            "Incorrect pairs",
        )
        for row in batch:
            row["passed"] = score(row, tasks[row["id"]], docs)
            if row["arm"] == "VERIFIED":
                check(
                    row["mode"] == "VERIFIED" and row["calls"] == row["tokens"] == 0,
                    "Unexpected direct path",
                )
            else:
                check(row["arm"] == "D", "Unexpected arm")
        pairs.extend(batch)

    repair = batch_data("repair")
    change = repair[4]["document"]
    check(
        change["documentId"] == "net-gap-model"
        and change["content"] == "暮云接入设备 | 设备型号 | 雨燕型",
        "Unexpected repair",
    )
    check(repair[8]["graph"]["relations"] == 1, "Repair not projected")
    replay = [r for r in repair if "trace" in r]
    connect(replay, batch_data("repair-paths"))
    check(
        [(r["stage"], r["id"]) for r in replay]
        == [
            (s, k)
            for s in ("gap", "published", "projected")
            for k in ("G05", "G06", "G02")
        ],
        "Incomplete repair",
    )
    snapshots = [replay[n]["snapshot"] for n in (0, 3, 6)]
    before, published, projected = snapshots
    check(
        before == last["isolated"]
        and projected == repair[-1]["isolated"]
        and published["epoch"] > before["epoch"]
        and published["pipeline"] == before["pipeline"]
        and projected["epoch"] == published["epoch"]
        and projected["pipeline"] != published["pipeline"],
        "Publication and graph changes were mixed",
    )
    for i, row in enumerate(replay):
        check(row["snapshot"] == snapshots[i // 3], "Mixed repair group")
        if row["stage"] != "gap":
            docs["net-gap-model"] = {**change, "space": "staff"}
        t = tasks[row["id"]]
        if row["id"] == "G05" and row["stage"] != "gap":
            t = {
                **t,
                "refuse": None,
                "terms": ["海棠维护组"],
                "evidence": {
                    "net-gap": "暮云接入设备",
                    "net-gap-model": "雨燕型",
                    "net-owner": "海棠维护组",
                },
            }
        row["passed"] = score(row, t, docs)
    return formal, pairs, replay


def summary(formal, pairs, replay):
    print("Formal", latency(formal), Counter(r["reason"] or "answer" for r in formal))
    for mode in ("D", "VERIFIED"):
        group = [r for r in pairs if r["mode"] == mode]
        print(
            mode,
            latency(group),
            "calls",
            sum(r["calls"] for r in group),
            "tokens",
            sum(r["tokens"] for r in group),
        )
        print(
            "G01–04",
            latency([r for r in group if r["id"] in {"G01", "G02", "G03", "G04"}]),
        )
    for r in replay:
        print(r["stage"], r["id"], r["ms"], r["cached"], r["steps"])
    for key, rs in (("formal", formal), ("paired", pairs), ("repair", replay)):
        failed = [(r["id"], r["mode"], r.get("stage")) for r in rs if not r["passed"]]
        print(key, len(rs) - len(failed), "/", len(rs), failed)
    return all(r["passed"] for r in formal + pairs + replay)


def monitoring():
    (old,) = read("monitor-without")
    (new,) = read("monitor-fixed")
    for measurement, root in ((old, ROOT), (new, ROOT / "patched")):
        check(
            measurement["jar"] == read("seed", root)[0]["jar"]
            and not measurement["vectorTable"]
            and measurement["waitSeconds"] >= 30,
            "Wrong stack or observation interval",
        )
    check(
        old["platformStatus"] == 500
        and old["missingTable"]
        and old["scheduledFailures"] >= 1
        and not old["pulses"],
        "Missing historical reproducer",
    )
    check(
        new["platformStatus"] == 200
        and new["pulses"] >= 1
        and not new["scheduledFailures"]
        and not new["vectorSelectFailed"]
        and old["jar"] != new["jar"],
        "Monitor regression",
    )
    return old, new


def diagnostic():
    a, *probes, b = read("f04", ROOT / "patched")
    task = next(t for t in cases() if t["id"] == "F04")
    check(
        a["jar"] == read("repair", ROOT / "patched")[0]["jar"]
        and a["request"] == task["request"]
        and a["isolated"] == b["isolated"]
        and a["main"] == b["main"],
        "Different diagnostic context",
    )
    check(
        [p["attempt"] for p in probes] == [1, 2, 3, 4, 5]
        and len({p["trace"] for p in probes}) == 5,
        "Missing probes",
    )
    for p in probes:
        check(not p["cached"], "Cached diagnostic")
        p["passed"] = score(p, task, documents())
    return probes


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument(
        "--gate",
        action="store_true",
        help="Return 1 for a candidate mismatch, even on a safe refusal",
    )
    args = cli.parse_args()
    results = {}
    for folder in (ROOT, ROOT / "patched"):
        print(folder.name)
        results[folder.name] = summary(*run(folder))
    monitoring()
    print("Additional F04", Counter(p["reason"] for p in diagnostic()))
    print("Strict candidate gate", "PASS" if results["patched"] else "HOLD")
    if args.gate and not results["patched"]:
        raise SystemExit(1)
