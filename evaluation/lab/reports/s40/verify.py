"""Read-only verifier for the archived stage-40 trials. Python 3.11+, no model or database required."""

import csv
import json
import math
from collections import Counter
from datetime import datetime
from pathlib import Path
from statistics import median

HERE = Path(__file__).resolve().parent


def read(name):
    with (HERE / f"{name}.jsonl").open(encoding="utf-8-sig") as src:
        return [json.loads(line) for line in src if line.strip()]


def epoch(iso):
    return datetime.fromisoformat(iso).timestamp()


def percentile(numbers, fraction):
    values = sorted(numbers)
    return values[math.ceil(fraction * len(values)) - 1] if values else None


def good(row):
    return bool(
        row.get("outcome") == "ANSWER_READY"
        and row["pieces"] > 0
        and row["citations"] > 0
    )


def metrics(label, rows):
    answers = [r for r in rows if good(r)]
    for row in answers:
        stages = row["stages"]
        if "generate" in stages:
            assert stages.index("verify") < stages.index("publish")
        stats = row["stats"]
        steps = stats["attempts"]
        assert all(a["complete"] or stats["missingReceipt"] for a in steps)
        assert sum(a["output"] or 0 for a in steps) <= stats["outputTokens"]
    elapsed = [r["ms"] for r in answers]
    stats = [r["stats"] for r in rows if r.get("stats")]
    calls = [a for s in stats for a in s["attempts"]]
    print(
        label,
        f"{len(answers)}/{len(rows)}",
        "terms",
        sum(r.get("ok", r.get("term", False)) for r in answers),
        "median",
        median(elapsed) if elapsed else None,
        "p95",
        percentile(elapsed, 0.95),
        "p99",
        percentile(elapsed, 0.99),
        "max",
        max(elapsed, default=None),
        "all median",
        median(r["ms"] for r in rows) if rows else None,
        "audits",
        sum("audit" in r["stages"] for r in rows),
        "thought",
        sum(s["thought"] for s in stats),
        "reduced",
        sum(s["reduced"] for s in stats),
        "degraded",
        sum(bool(r["degraded"]) for r in rows)
        if all("degraded" in r for r in rows)
        else None,
        "missing",
        sum(s["missingReceipt"] for s in stats),
        "receipts",
        sum(a["complete"] for a in calls),
        "/",
        len(calls),
        "cached",
        sum(bool(r.get("cached")) for r in rows),
        "results",
        dict(Counter(a["result"] for a in calls)),
    )
    if stats:
        print(
            "  known input/output/reasoning",
            [
                sum(s[k] for s in stats)
                for k in ("inputTokens", "outputTokens", "reasoningTokens")
            ],
            "answer failures",
            dict(
                Counter(
                    r.get("reason") or r.get("error") or r.get("status")
                    for r in rows
                    if not good(r)
                )
            ),
        )


def experiment(name):
    head, *body, tail = read(name)
    assert head["type"] == "start" and tail["type"] == "end"
    assert (
        abs((epoch(tail["utc"]) - epoch(head["utc"])) * 1000 - tail["elapsed"]) < 2000
    )
    rows = [r for r in body if r["type"] == "request"]
    assert len(rows) == tail["requests"] and {r["n"] for r in rows} == set(
        range(1, len(rows) + 1)
    )
    assert all(
        0 <= r["start"] <= r["start"] + r["ms"] <= tail["elapsed"] + 1 for r in rows
    )
    samples = [r for r in rows if r["batch"] >= 0]
    misses = [r["batch"] for r in body if r["type"] == "missed"]
    if head["profile"] == "max":
        assert len(samples) == 6 and all(
            r["mode"] == "MAX" and r["i"] == 1 for r in samples
        )
    elif head["profile"] == "burst":
        assert Counter(r["batch"] for r in samples) == {0: 12, 1: 24, 2: 32}
    elif head["profile"] == "soak":
        minutes = head["minutes"]
        assert tail["elapsed"] >= minutes * 60000
        assert len(rows) == len(samples) + 1
        assert len(samples) + 12 * len(misses) == minutes * 48
        assert {(r["batch"], r["lane"]) for r in samples} == {
            (i, j) for i in range(minutes * 4) if i not in misses for j in range(12)
        }
        print(
            name,
            head["utc"],
            tail["utc"],
            "elapsed",
            tail["elapsed"],
            "missed",
            misses,
            "peak",
            tail["peak"],
        )
        if name == "hour":
            assert minutes == 60
            resources(epoch(head["utc"]), epoch(tail["utc"]))
    else:
        raise ValueError(head)
    metrics(name, samples)
    return samples


def resources(start, end):
    with (HERE / "hour.csv").open(encoding="utf-8-sig") as src:
        rows = list(csv.DictReader(src))
    nodes = {r["node"] for r in rows}
    assert nodes == {
        f"rerag40-{role}-{peer}" for role in ("app", "pg", "edge") for peer in "ab"
    }
    for node in sorted(nodes):
        series = [r for r in rows if r["node"] == node]
        times = [int(r["epoch"]) for r in series]
        assert times == sorted(set(times)) and times[0] <= start and times[-1] >= end
        mem = [float(r["containerMiB"]) for r in series]
        print(
            node,
            len(mem),
            "samples; MiB start/end/peak",
            mem[0],
            mem[-1],
            max(mem),
            "CPU peak",
            max(float(r["cpuPercent"]) for r in series),
            "restarts",
            max(int(r["restarts"]) for r in series),
            "states",
            dict(Counter(r["health"] for r in series)),
        )
    print(
        "replication",
        Counter(
            r["replication"].split(":")[2] if ":" in r["replication"] else "unconfirmed"
            for r in series
        ),
    )
    print(
        "min free memory/swap MiB",
        min(int(r["availableMiB"]) for r in rows),
        min(int(r["swapFreeMiB"]) for r in rows),
    )


def minute_table(rows):
    """Tidy one-minute cohorts by scheduled batch, with nearest prior host readings at the end of each minute."""
    import sys

    start = epoch(read("hour")[0]["utc"]) + min(r["start"] for r in rows) / 1000
    with (HERE / "hour.csv").open(encoding="utf-8-sig") as stream:
        samples = list(csv.DictReader(stream))
    output = []
    for minute in range(60):
        cohort = [r for r in rows if r["batch"] // 4 == minute]
        answers = [r for r in cohort if good(r)]
        ms = [r["ms"] for r in answers]
        available = [s for s in samples if int(s["epoch"]) <= start + 60 * (minute + 1)]
        latest = {s["node"]: s for s in available}
        values = {
            "minute": minute + 1,
            "planned": 48,
            "offered": len(cohort),
            "answered": len(answers),
            "terms": sum(r["ok"] for r in answers),
            "p50_ms": median(ms) if ms else "",
            "p95_ms": percentile(ms, 0.95) or "",
            "max_ms": max(ms, default=""),
            "degraded": sum(bool(r.get("degraded")) for r in cohort),
            "incomplete": sum(
                r.get("stats", {}).get("missingReceipt", False) for r in cohort
            ),
            "sample_epoch": latest["rerag40-app-a"]["epoch"],
            "app_a_MiB": latest["rerag40-app-a"]["containerMiB"],
            "app_b_MiB": latest["rerag40-app-b"]["containerMiB"],
            "available_MiB": latest["rerag40-app-b"]["availableMiB"],
        }
        output.append({k: str(v) for k, v in values.items()})
    path = HERE / "minutes.csv"
    if "--write-minutes" in sys.argv:
        with path.open("w", encoding="utf-8", newline="") as target:
            writer = csv.DictWriter(
                target, fieldnames=output[0].keys(), lineterminator="\n"
            )
            writer.writeheader()
            writer.writerows(output)
    with path.open(encoding="utf-8", newline="") as stream:
        assert list(csv.DictReader(stream)) == output


def hour_details(rows):
    minute_table(rows)
    for key in ("mode", "gateway", "node", "status"):
        print(key, dict(Counter(r.get(key) for r in rows)))
    print(
        "first event / trusted text P95 ms",
        percentile([r["first"] for r in rows if good(r)], 0.95),
        percentile([r["delta"] for r in rows if good(r)], 0.95),
    )
    for mode in ("FAST", "DEEP", "MAX"):
        metrics(mode, [r for r in rows if r["mode"] == mode])
    for start, stop in (
        (0, 5),
        (0, 21),
        (0, 15),
        (15, 30),
        (30, 45),
        (45, 60),
        (55, 60),
    ):
        metrics(
            f"{start}-{stop}min",
            [r for r in rows if start * 4 <= r["batch"] < stop * 4],
        )
    print(
        "attention",
        [
            (r["n"], r.get("reason") or r.get("error"), r["ms"])
            for r in rows
            if not r.get("ok")
            or r.get("degraded")
            or r.get("stats", {}).get("missingReceipt")
        ][:25],
    )


def outage(name):
    initial, down, up, kill, recover, durable, replica = read(name)
    assert min(initial["initial"].values()) > 0 and down["survivor"] == {
        "a": 0,
        "b": 20,
    }
    assert (
        down["gateway"] == "b"
        and down["chunks"] > 0
        and min(up["restored"].values()) > 0
    )
    writer = kill["active"].split()[-1]
    assert not initial["db"].startswith("ha40_" + writer)
    assert replica["status"].startswith("ha40_" + writer + "|streaming|sync|")
    attempts = recover["observations"]
    assert recover["readable"] and attempts[-1][1] == 200
    assert (
        durable["sameId"]
        and durable["messages"] == 4
        and durable["newAnswer"]
        and not durable["replayChunks"]
    )
    if name == "reverse":
        assert attempts[0][1:] == [503, "2"]
    print(name, writer, "HTTP probes", attempts, "through write", durable["fromKill"])


def fixture(name):
    before, trial, during, after = read(name)
    assert (
        before["states"] == after["states"]
        and before["totals"] == after["totals"] == []
    )
    assert trial["added"]["added"] == trial["repeated"]["duplicates"] == 3
    assert (
        trial["invalid"] == 400
        and trial["conflict"] == 409
        and trial["denied"] == [403, 403]
    )
    assert all(during["states"][k] == 1 for k in ("BILL_ONLY", "MATCH", "DIFFERENCE"))
    assert {t["currency"]: t["amount"] for t in during["totals"]} == {
        "CNY": "0.0200000000",
        "USD": "0.0010000000",
    }
    print(name, after["internal"])


def reconcile():
    a, b = (read(n)[0] for n in ("pre-hour", "post-hour"))

    def change(key):
        return {
            k: b[key].get(k, 0) - a[key].get(k, 0) for k in set(a[key]) | set(b[key])
        }

    turns = change("internal")
    assert turns["turns"] == sum(v for k, v in turns.items() if k != "turns")
    print("ledger delta including warmup", turns, "calls", change("states"))


def protocol():
    *modes, denial, controls = read("contract")
    assert Counter(r["mode"] for r in modes) == {"FAST": 3, "DEEP": 3, "MAX": 3}
    for r in modes:
        if r["outcome"] == "ANSWER_READY":
            assert r["citations"] and r["pieces"]
            assert r["events"].index("verify") < r["events"].index("publish")
        else:
            assert not r["pieces"]
    assert denial["reason"] == "NO_EVIDENCE" and denial["deltas"] == 0
    assert controls["modeConflict"] and controls["replay"]
    assert (
        controls["cancellationStatus"] == [404, 204]
        and controls["committedMessages"] == 2
    )
    assert (
        controls["invalidMode"] == 400
        and controls["metrics"] == 200
        and controls["deniedMetrics"] == 403
    )
    print(
        "protocol",
        Counter(r["outcome"] for r in modes),
        denial["reason"],
        "replay and access checks OK",
    )


def crossover():
    rows = read("crossover")
    assert len(rows) == 24
    for i in range(12):
        a, b = rows[2 * i : 2 * i + 2]
        assert a["i"] == b["i"] == i and a["topic"] == b["topic"]
        assert (
            a["version"] == ("old" if i % 2 == 0 else "new")
            and a["version"] != b["version"]
        )
    for version in ("old", "new"):
        selected = [r for r in rows if r["version"] == version]
        metrics(version, selected)
        for topic in ("retrieval", "weights", "hyde"):
            metrics(version + " " + topic, [r for r in selected if r["topic"] == topic])


if __name__ == "__main__":
    if not __debug__:
        raise ValueError("Assertions are required")
    for profile in ("baseline", "pilot", "compact", "concise", "review", "paired"):
        experiment(profile)
    for report in ("outage", "reverse"):
        outage(report)
    for bill in ("fixture", "fixed"):
        fixture(bill)
    for reference in ("../s39/release-soak", "../s39/after-soak"):
        experiment(reference)
    summary = (HERE / "hour-summary.txt").read_text(encoding="utf-8-sig").splitlines()
    digest = (HERE / "s40.sha256").read_text(encoding="utf-8-sig").split()[0]
    assert summary[-1] == "SOAK_OK hour"
    for node in ("a", "b"):
        assert summary.count(f"{node} {digest}") == 2
    hour_details(experiment("hour"))
    reconcile()
    experiment("burst")
    experiment("release-max")
    crossover()
    protocol()
