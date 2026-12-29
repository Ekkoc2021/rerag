"""Recompute the chapter observations from local fixtures, never from a live account."""

import argparse
import hashlib
import json
import re
import sys
from pathlib import Path
from statistics import median

HERE = Path(__file__).resolve().parent
TELECOM = HERE.parent / "telecom"
sys.path.insert(0, str(TELECOM))
from verify import cases, check, documents, score, verify_source

TASKS = {case["id"]: case for case in cases()}
DOCS = documents()
QUESTIONS = {"B01", "B02", "B04", "B05", "B06", "B07", "N01", "N02", "N07", "H19"}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read(folder, name):
    text = (folder / f"source28-{name}.jsonl").read_text("utf8")
    check(
        not re.search(
            r"(?i)authorization|bearer |api[_-]?key|password|sk-[a-z0-9]{16}", text
        ),
        "Unexpected credentials",
    )
    rows = [json.loads(line) for line in text.splitlines()]
    check(rows[0]["snapshot"] == rows[-1]["snapshot"], "Changed snapshot")
    check(all(r["ms"] >= 0 for r in rows[1:-1]), "Invalid timing")
    return rows


def group(rows, kind, keys, field="id"):
    events = [r for r in rows if r["kind"] == kind]
    by_key = {r[field]: r for r in events}
    check(len(events) == len(keys) and set(by_key) == keys, kind)
    return by_key


def primary(rows):
    check(rows[0]["tasks"] == sha(TELECOM / "frozen.json"), "Different fixtures")
    events = rows[1:-1]
    check(len(events) == 37, "Primary event count")
    for row in events:
        status = {"changed": 409, "foreign": 404}.get(row["id"], 200)
        check(row["status"] == status, row["id"])
    ranks = group(events, "rank", QUESTIONS)
    answers = group(events, "answer", QUESTIONS)
    traces = set()
    for key, row in ranks.items():
        task = TASKS[key]
        check(
            row["actor"] == task["actor"] and row["vector"] and row["rerank"] == "OK",
            key,
        )
        for leg in ("lexical", "dense", "fused", "ranked"):
            check(row[leg], (key, leg))
            for chunk in row[leg]:
                verify_source(chunk, task, DOCS)
        reply = answers[key]
        check(not reply["cached"] and score(reply, task, DOCS), key)
        traces.update((row["trace"], reply["trace"]))
    check(None not in traces and len(traces) == 20, "Duplicate traces")
    for key, first, last in [
        ("B04", "old-branch", "old-branch"),
        ("B05", "branch", "branch"),
        ("N02", "notice-a", "notice-b"),
    ]:
        check(ranks[key]["fused"][0].split(":")[0] == first, key)
        check(ranks[key]["ranked"][0].split(":")[0] == last, key)
    diag = group(events, "diagnose", {"B06", "H19", "N07"})
    for key, count, cited in (("B06", 1, 1), ("H19", 3, 2), ("N07", 0, 0)):
        result = diag[key]["detail"]
        check(result["rounds"] == 1 and len(result["eligible"]) == count, key)
        check(len(set(result["citations"])) == cited, key)
        check(set(result["citations"]) <= set(result["eligible"]), key)
        for chunk in result["eligible"]:
            verify_source(chunk, TASKS[key], DOCS)
        for step in result["steps"]:
            for chunk in step["candidates"]:
                verify_source(chunk, TASKS[key], DOCS)
    check(diag["N07"]["detail"]["refusal"] == "NO_EVIDENCE", "N07")
    strategies = {
        "NAIVE",
        "RERAG",
        "ADVANCED",
        "CRAG",
        "ADAPTIVE",
        "SELF_RAG",
        "AGENTIC",
    }
    trials = group(events, "strategy", strategies, "strategy")
    for trial in trials.values():
        check(trial["id"] == "H19" and trial["hits"], "H19 experiment")
        for chunk in trial["hits"]:
            verify_source(chunk, TASKS["H19"], DOCS)
    check(trials["AGENTIC"]["actions"].count("RETRIEVE") == 2, "Fan out")
    check("CRAG_SUPPORTED" in trials["CRAG"]["actions"], "CRAG")
    turns = group(
        events, "conversation", {"ask", "replay", "changed", "next", "foreign"}
    )
    ask = turns["ask"]
    replay = turns["replay"]
    check(ask["trace"] and not ask["cached"] and replay["cached"], "Replay")
    check(
        all(ask[k] == replay[k] for k in ("trace", "answer", "citations")),
        "Changed replay",
    )
    check("30 GEL" in ask["answer"] and "45 GB" in turns["next"]["answer"], "Context")
    for key in ("changed", "foreign"):
        check(not turns[key]["answer"] and not turns[key]["citations"], key)
    previews = group(events, "preview", {"sheet44.png", "sheet62.png"})
    for name, expected, confidence in [
        ("sheet44.png", "湖光", 94),
        ("sheet62.png", "湖区", 87),
    ]:
        preview = previews[name]
        check(preview["sha"] == sha(HERE.parent / "meeting/images" / name), name)
        (part,) = preview["parts"]
        check(part["sourceAnchor"] == f"p1-L1-L4@ocr-{confidence}", name)
        check(
            all(x in part["text"] for x in (expected, "30 天", "90 元", "18 月")), name
        )
    print(
        "Formal 10/10, median ms", round(median(r["ms"] for r in answers.values()), 2)
    )
    print("Conversation ms", ask["ms"], replay["ms"], "OCR mismatch retained: sheet62")


def paths(rows):
    events = {(r["actor"], r["arm"]): r for r in rows[1:-1]}
    check(len(rows) == 6 and len(events) == 4, "Missing paths")
    for arm in ("D", "VERIFIED"):
        good = events["staff", arm]
        denied = events["operator", arm]
        for row in (good, denied):
            check(row["id"] == "meeting20-G01" and row["status"] == 200, arm)
        check(good["answered"] and good["expected"] and good["reason"] is None, arm)
        check(
            sorted(good["refs"]) == ["meet20-owner", "meet20-place", "meet20-serial"],
            arm,
        )
        check(
            not denied["answered"]
            and not denied["refs"]
            and denied["reason"] == "NO_EVIDENCE",
            arm,
        )
        check(good["calls"] == (2 if arm == "D" else 0), arm)
        print(arm, good["ms"], "ms", good["calls"], "calls, denied control OK")


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("folder", type=Path, nargs="?", default=HERE / "reports")
    folder = cli.parse_args().folder
    first = read(folder, "primary")
    second = read(folder, "paths")
    check(first[0]["snapshot"] == second[0]["snapshot"], "Different snapshots")
    print(first[0]["snapshot"])
    primary(first)
    paths(second)
