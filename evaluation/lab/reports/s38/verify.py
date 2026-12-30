"""Offline audit of this pilot's redacted records. No browser, provider or database."""

import json
import math
import statistics
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
BASE = HERE.parent / "regression-ff7f815"
sys.path.insert(0, str(HERE.parents[3] / "scripts"))
from evaluate import summarize


def lines(path):
    return [json.loads(line) for line in path.read_text("utf8").splitlines()]


def stats(title, rows, size, passed):
    assert (
        len(rows)
        == size
        == len({r["id"] for r in rows})
        == len({r["run"] for r in rows})
    )
    failed = [r["id"] for r in rows if not passed(r)]
    times = sorted(r["ms"] for r in rows)
    print(
        title,
        f"{size - len(failed)}/{size}",
        failed,
        "median",
        statistics.median(times),
        "p95",
        times[math.ceil(0.95 * size) - 1],
        "cache",
        sum(r["cached"] for r in rows),
        "degraded",
        sum(r["degraded"] for r in rows),
    )


def correct(row):
    if row["degraded"]:
        return False
    if "refusalMatch" in row:
        return row["refusalMatch"]
    return row["answered"] and row["citations"]["all"]


def historic(row, labels):
    if row["degraded"]:
        return False
    if row["expectRefusal"]:
        reason = labels[row["id"]]["refuse"]
        expected = "ESCALATED" if reason == "OUT_OF_SCOPE" else "REFUSED"
        return row["outcome"] == expected and row["reason"] == reason
    return row["outcome"] == "ANSWER_READY" and row["full"] and not row["missingTerms"]


def suite(folder):
    print(folder.name)
    for name in ("answers" if folder == BASE else "dev", "rank"):
        rows = lines(folder / f"{name}.jsonl")
        assert summarize(rows) == json.loads(
            (folder / f"{name}.json").read_text("utf8")
        )
        assert {r["id"] for r in rows} == {
            c["id"] for c in lines(HERE.parents[1] / "cases.jsonl")
        }
        if name != "rank":
            stats(name, rows, 60, correct)
    for version in (1, 2):
        name = f"holdout-v{version}.jsonl"
        labels = {c["id"]: c for c in lines(HERE.parents[1] / name)}
        stats(name, lines(folder / name), 24, lambda r, ref=labels: historic(r, ref))
    for backend in ("ELASTICSEARCH", "GRAPH"):
        rows = [r for r in lines(folder / "meeting.jsonl") if r["mode"] == backend]
        stats(backend, rows, 30, lambda r: r["correct"])
    for key in ("X04", "J12"):
        rows = [r for r in lines(folder / "retry.jsonl") if r["id"] == key]
        assert len(rows) == 4
        print(key, [r["diagnostic"]["verification"] for r in rows])


def streams(file):
    print(file.name)
    rows = lines(file)
    assert rows[-1]["case"] == "contracts"
    assert (
        rows[-1]["cancellationStatus"] == [404, 204]
        and rows[-1]["committedMessages"] == 2
    )
    assert rows[-1]["replay"] and rows[-1]["modeConflict"]
    assert (
        rows[-1]["invalidMode"],
        rows[-1]["metrics"],
        rows[-1]["deniedMetrics"],
    ) == (400, 200, 403)
    assert rows[-2]["case"] == "refusal" and rows[-2]["deltas"] == 0
    modes = rows[:-2]
    assert any(
        r["stats"]["thought"] and r["stats"]["reasoningTokens"] > 0 for r in modes
    )
    assert len(modes) == (6 if file.name == "stream.jsonl" else 9)
    assert len({(r["i"], r["mode"]) for r in modes}) == len(modes)
    assert all(r["stats"]["mode"] == r["mode"] for r in modes)
    for r in modes:
        s = r["stats"]
        assert (
            r["outcome"] == "ANSWER_READY" if r["pieces"] else r["outcome"] == "REFUSED"
        )
        if r["pieces"]:
            assert r["citations"] and "publish" in r["events"]
            if "generate" in r["events"]:
                assert r["events"].index("verify") < r["events"].index("publish")
        print(
            r["i"],
            r["mode"],
            r["reason"] or r["outcome"],
            r["first"],
            r.get("firstDelta"),
            s["elapsedMs"],
            s["reasoningTokens"],
            r["pieces"],
        )


if __name__ == "__main__":
    if not __debug__:
        raise ValueError("Assertions are required")
    for group in (BASE, HERE / "pilot", HERE):
        suite(group)
    streams(HERE / "stream.jsonl")
    streams(HERE / "live.jsonl")

    streams(HERE / "release.jsonl")
    streams(HERE / "repeat.jsonl")
    repeat = lines(HERE / "release-dev.jsonl")
    assert summarize(repeat) == json.loads(
        (HERE / "release-dev.json").read_text("utf8")
    )
    assert {r["id"] for r in repeat} == {r["id"] for r in lines(HERE / "dev.jsonl")}
    stats("release-dev", repeat, 60, correct)
    for file in (
        "failures-retest.jsonl",
        "release-retest.jsonl",
        "repeat-retest.jsonl",
    ):
        rows = lines(HERE / file)
        assert len(rows) == 6
        assert {r["id"] for r in rows} == {"X04", "J12", "M01", "M02", "N02", "C06"}
        assert all(r["ok"] and not r["degraded"] and not r["missing"] for r in rows)
        print(file, "ok", len(rows), "cached", [r["id"] for r in rows if r["cached"]])
    cancelled = json.loads((HERE / "abort.json").read_text("utf8"))
    assert cancelled["stoppedAt"] in ("thinking", "draft")
    assert cancelled["status"] == 204 and cancelled["closed"] == 404
    assert cancelled["pieces"] == cancelled["messages"] == 0
    graph = json.loads((HERE / "graph.json").read_text("utf8"))
    assert len(graph) == 10 and all(row["match"] for row in graph[:7])
    assert graph[7]["paths"] and not graph[7]["internal"] and not graph[8]["paths"]
    assert graph[9]["team"] and len(graph[9]["refs"]) == 3
    strategies = lines(HERE / "strategies.jsonl")
    assert (
        len({(r["Strategy"], r["Expansion"], r["Backend"]) for r in strategies}) == 12
    )
    assert all(
        r["outcome"] == "ANSWER_READY" and r["citations"] and not r["degraded"]
        for r in strategies
    )
    print("active cancellation, OCR, graph access, retrieval configurations OK")
