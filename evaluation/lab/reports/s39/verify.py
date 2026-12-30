"""Recompute the latency, coverage and failure counts without a database or provider."""

import csv
import json
import math
import statistics
from collections import Counter
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent


def lines(name):
    with (HERE / f"{name}.jsonl").open(encoding="utf-8-sig") as source:
        return [json.loads(line) for line in source if line.strip()]


def quantile(values, q=0.95):
    values = sorted(values)
    return values[math.ceil(len(values) * q) - 1] if values else None


def report(label, rows):
    replies = [
        r
        for r in rows
        if r.get("outcome") == "ANSWER_READY" and r["pieces"] and r["citations"]
    ]
    for r in replies:
        if "generate" in r["stages"]:
            assert r["stages"].index("verify") < r["stages"].index("publish")
        if r["stats"].get("attempts"):
            attempts = r["stats"]["attempts"]
            assert sum(a["output"] or 0 for a in attempts) <= r["stats"]["outputTokens"]
            assert all(a["complete"] or r["stats"]["missingReceipt"] for a in attempts)
    good = [r for r in replies if r["ok"]]
    metrics = [r["ms"] for r in replies]
    stats = [r["stats"] for r in rows if "stats" in r]
    print(
        label,
        "offered",
        len(rows),
        "answer",
        len(replies),
        "terms",
        len(good),
        "statuses",
        dict(Counter(str(r.get("status", "no_http")) for r in rows)),
        "firstEvent95",
        quantile([r["first"] for r in replies]),
        "firstText95",
        quantile([r["delta"] for r in replies]),
        "median",
        statistics.median(metrics) if metrics else None,
        "p95",
        quantile(metrics),
        "p99",
        quantile(metrics, 0.99),
        "max",
        max(metrics, default=None),
        "cache",
        sum(bool(r.get("cached")) for r in rows),
        "degraded",
        sum(bool(r.get("degraded")) for r in rows),
        "backup",
        sum(s["fallback"] for s in stats),
        "reduced",
        sum(s.get("reduced", False) for s in stats),
        "missing",
        sum(s["missingReceipt"] for s in stats),
        "nodes",
        dict(Counter(r.get("node") for r in rows)),
    )
    attempts = [a for s in stats for a in s.get("attempts", [])]
    if attempts:
        print(
            "  generation",
            dict(Counter(a["result"] for a in attempts)),
            "complete",
            sum(a["complete"] for a in attempts),
            "/",
            len(attempts),
        )


def check(name):
    data = lines(name)
    head, tail = data[0], data[-1]
    assert head["type"] == "start" and tail["type"] == "end"
    profile = head["profile"]
    rows = [r for r in data if r["type"] == "request"]
    assert len(rows) == tail["requests"]
    assert {r["n"] for r in rows} == set(range(1, len(rows) + 1))
    assert all(
        0 <= r["start"] <= r["start"] + r["ms"] <= tail["elapsed"] + 1 for r in rows
    )
    measured = [r for r in rows if r["batch"] >= 0]
    missed = [r["batch"] for r in data if r["type"] == "missed"]
    if profile == "burst":
        assert Counter(r["batch"] for r in measured) == {0: 12, 1: 24, 2: 32}
    if profile == "max":
        assert len(measured) == 6 and all(
            r["mode"] == "MAX" and r["i"] == 1 for r in measured
        )
    if profile == "soak":
        assert tail["elapsed"] >= head["minutes"] * 60000
        assert len(measured) + 12 * len(missed) == 48 * head["minutes"]
        batches = {r["batch"] for r in measured}
        assert batches.isdisjoint(missed)
        assert batches.union(missed) == set(range(4 * head["minutes"]))
        assert len({(r["batch"], r["lane"]) for r in measured}) == len(measured)
        print("scheduled modes", dict(Counter(r["mode"] for r in measured)))
        assert all(n == 12 for n in Counter(r["batch"] for r in measured).values())
        print(
            "soak",
            head["utc"],
            tail["utc"],
            "peak offered",
            tail["peak"],
            "missed",
            missed,
        )
    report(name, measured)
    if profile == "burst":
        for batch in range(3):
            report(f"  wave {batch}", [r for r in measured if r["batch"] == batch])
    if profile == "soak" and head["minutes"] > 5:
        for part in (
            measured_slice(measured, 0, 20),
            measured_slice(measured, head["minutes"] * 4 - 20, head["minutes"] * 4),
        ):
            report("  5 min", part)
    return measured


def measured_slice(data, start, end):
    return [row for row in data if start <= row["batch"] < end]


def resources():
    with (HERE / "resources.csv").open(encoding="utf-8-sig") as source:
        rows = list(csv.DictReader(source))
    assert rows and {r["node"] for r in rows} == {"a", "b"}
    soak = lines("after-soak")
    start, end = (datetime.fromisoformat(soak[i]["utc"]).timestamp() for i in (0, -1))
    for node in ("a", "b"):
        series = [r for r in rows if r["node"] == node]
        epochs = [int(r["epoch"]) for r in series]
        assert epochs == sorted(set(epochs))
        assert epochs[0] <= start and end <= epochs[-1]
        mem = [float(r["containerMiB"]) for r in series]
        print(
            "node",
            node,
            "samples",
            len(series),
            "start/end/peak MiB",
            mem[0],
            mem[-1],
            max(mem),
            "peak CPU",
            max(float(r["cpuPercent"]) for r in series),
            "max restarts",
            max(int(r["restarts"]) for r in series),
            "unhealthy",
            sum(r["health"] != "healthy" for r in series),
        )
    print("host min available MiB", min(int(r["availableMiB"]) for r in rows))


def peer_checks(name):
    duplicate, cancel, ledger = lines(name)
    assert duplicate["sameMessage"] and duplicate["changedModeConflict"]
    assert duplicate["ownerChunks"] > 0 and duplicate["peerChunks"] == 0
    assert (
        cancel["statuses"] == [404, 204]
        and cancel["pieces"] == 0
        and cancel["messages"] == 2
    )
    assert ledger["curator"] == 200 and ledger["learner"] == 403
    assert {entry["node"] for entry in ledger["rows"]} == {"a", "b"}
    for row in ledger["rows"]:
        assert (
            sum(row[key] for key in ("complete", "missing", "pending", "orphan"))
            == row["attempts"]
        )
    print(
        name,
        "cancel ms",
        cancel["latency"],
        "orphan attempts",
        sum(r["orphan"] for r in ledger["rows"]),
    )


def contracts():
    *modes, refusal, controls = lines("release-contract")
    assert Counter(r["mode"] for r in modes) == {"FAST": 3, "DEEP": 3, "MAX": 3}
    assert all(
        r["outcome"] == "ANSWER_READY" and r["pieces"] > 0 and r["citations"] > 0
        for r in modes
    )
    assert all(
        r["events"].index("verify") < r["events"].index("publish") for r in modes
    )
    assert any(
        r["stats"]["thought"] and r["stats"]["reasoningTokens"] > 0 for r in modes
    )
    assert refusal["reason"] == "NO_EVIDENCE" and refusal["deltas"] == 0
    assert (
        controls["replay"]
        and controls["modeConflict"]
        and controls["invalidMode"] == 400
    )
    assert (
        controls["cancellationStatus"] == [404, 204]
        and controls["committedMessages"] == 2
    )
    assert controls["metrics"] == 200 and controls["deniedMetrics"] == 403
    print("three modes, refusal, cancellation, replay and metrics verified")


def faults():
    (quota,) = lines("release-quota")
    calls = quota["calls"]
    assert [r["status"] for r in calls] == [200] * 120 + [429] * 2
    assert Counter(r["node"] for r in calls[:120]) == {"a": 60, "b": 60}
    assert (
        all(int(r["backoff"]) > 0 for r in calls[-2:]) and quota["unknownTurn"] == 404
    )
    budget = lines("release-budget")
    assert Counter(r["outcome"] for r in budget) == {"REFUSED": 1, "ANSWER_READY": 2}
    for r in budget:
        assert r["stats"]["fallback"] and r["stats"]["missingReceipt"]
        assert r["stats"]["attempts"][0]["result"] == "DEADLINE"
        if r["outcome"] == "REFUSED":
            assert (
                r["reason"] == "VERIFICATION_FAILED"
                and r["stats"]["verification"] == "UNIT"
            )
            assert (
                "publish" not in r["events"]
                and r["citations"] == 0
                and r["stats"]["firstDeltaMs"] == -1
            )
        else:
            assert r["citations"] and r["events"].index("verify") < r["events"].index(
                "publish"
            )
    stop, lost, retry, replay, single, back = lines("release-failover")
    assert (
        stop["killed"] == "a"
        and lost["published"] == 0
        and retry["nodes"] == ["a", "b"]
    )
    assert (
        retry["recovered"]
        and retry["outcome"] == "ANSWER_READY"
        and retry["citations"] > 0
    )
    assert retry["fromStopMs"] == retry["ms"] - stop["ms"]
    assert replay["sameId"] and replay["messages"] == 2 and replay["replayChunks"] == 0
    assert single["nodes"] == ["b"] * 8 and set(back["nodes"]) == {"a", "b"}
    print(
        "quota, forced fallback and failover verified. Stop to answer ms",
        retry["fromStopMs"],
    )


if __name__ == "__main__":
    if not __debug__:
        raise ValueError("Assertions are required")
    for phase in ("before", "pilot", "after"):
        for suite in ("max", "burst"):
            check(f"{phase}-{suite}")
    check("before-soak")
    check("after-soak")
    resources()
    for suite in ("max", "burst", "soak"):
        check(f"release-{suite}")
    for stage in ("pressure", "release"):
        peer_checks(f"{stage}-peer")
    faults()
    contracts()
