"""Recompute local regression counts from redacted records. No network or credentials."""

import json
import math
import statistics
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
LAB = HERE.parents[1]
sys.path.insert(0, str(LAB.parents[1] / "scripts"))

from evaluate import summarize


def read_json(name):
    return json.loads((HERE / name).read_text(encoding="utf8"))


def read_lines(path):
    return [json.loads(line) for line in path.read_text(encoding="utf8").splitlines()]


def report(label, rows, passed):
    times = sorted(row["ms"] for row in rows)
    failed = [row["id"] for row in rows if not passed(row)]
    assert len({row["id"] for row in rows}) == len(rows)
    assert len({row["run"] for row in rows}) == len(rows)
    print(
        label,
        f"{len(rows) - len(failed)}/{len(rows)}",
        "P50/P95",
        statistics.median(times),
        times[math.ceil(0.95 * len(times)) - 1],
        "cached",
        sum(row["cached"] for row in rows),
        "degraded",
        sum(row["degraded"] for row in rows),
        "misses",
        failed,
    )


def dev_pass(row):
    if row.get("degraded") or "error" in row:
        return False
    if "refusalMatch" in row:
        return row["refusalMatch"]
    return row["answered"] and row["citations"]["all"]


def historic_pass(row, case):
    if row.get("degraded") or "error" in row:
        return False
    if "refuse" in case:
        # ReasoningResult guarantees no answer for either non-answer outcome.
        # OUT_OF_SCOPE escalations must not be scored as an ordinary refusal.
        outcome = "ESCALATED" if case["refuse"] == "OUT_OF_SCOPE" else "REFUSED"
        return row["outcome"] == outcome and row["reason"] == case["refuse"]
    return row["outcome"] == "ANSWER_READY" and row["full"] and not row["missingTerms"]


def main():
    if not __debug__:
        raise RuntimeError("Run with assertions enabled")
    ids = {x["id"] for x in read_lines(LAB / "cases.jsonl")}
    for name in ("answers", "rank"):
        rows = read_lines(HERE / f"{name}.jsonl")
        assert {row["id"] for row in rows} == ids and len(rows) == len(ids) == 60
        assert summarize(rows) == read_json(f"{name}.json")
        if name == "answers":
            report("Development", rows, dev_pass)
    for version in (1, 2):
        filename = f"holdout-v{version}.jsonl"
        cases = {c["id"]: c for c in read_lines(LAB / filename)}
        rows = read_lines(HERE / filename)
        assert {r["id"] for r in rows} == cases.keys() and len(rows) == 24
        report(
            filename,
            rows,
            lambda row, labels=cases: historic_pass(row, labels[row["id"]]),
        )
    replay = read_lines(HERE / "retry.jsonl")
    assert any(r["id"] == "H23" and r["match"] and r["answerNull"] for r in replay)
    for mode in ("ELASTICSEARCH", "GRAPH"):
        rows = [r for r in read_lines(HERE / "meeting.jsonl") if r["mode"] == mode]
        assert len(rows) == 30
        report(mode, rows, lambda r: r["correct"])
    http = read_json("http.json")
    probes = {r["test"]: r for r in http["probes"]}
    assert probes["sse"]["status"] == 406
    for key in ("normal", "options", "SELF_RAG"):
        assert probes[key]["contentType"] == "application/json"
        assert probes[key]["status"] == 200 and probes[key]["outcome"] == "ANSWER_READY"
    assert len(http["exports"]) == 5 and http["learnerExport"] == 403
    for item in http["exports"]:
        archive = LAB.parent / "feedback37" / (item["format"].lower() + ".jsonl")
        assert item["identical"] and item["n"] == len(read_lines(archive))
    graph = read_json("graph.json")
    assert len(graph) == 10 and all(item["match"] for item in graph[:7])
    assert len(graph[7]["paths"]) == 4 and not graph[7]["internal"]
    assert graph[8]["status"] == 200 and not graph[8]["paths"]
    assert graph[9]["team"] and len(graph[9]["refs"]) == 3
    strategies = read_lines(HERE / "strategies.jsonl")
    assert len(strategies) == 12
    assert all(r["outcome"] == "ANSWER_READY" and r["citations"] for r in strategies)
    print(
        "Response contracts, feedback exports, OCR, graph and strategy records verified."
    )


if __name__ == "__main__":
    main()
