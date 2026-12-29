"""Recompute stage 18 exercises offline. Standard library, no credentials or network."""
import argparse
import json
from collections import Counter
from math import ceil
from pathlib import Path
from statistics import median

from teach18 import LEGS, prepare, schedule

ROOT = Path(__file__).resolve().parents[1] / "evaluation/lab/reports"


def load_json(name):
    return json.loads((ROOT / name).read_text(encoding="utf-8-sig"))


def lines(name):
    return [json.loads(line) for line in (ROOT / name).read_text(encoding="utf-8-sig").splitlines()]


def require(value, reason):
    if not value:
        raise ValueError(reason)


def read_stage(name, items, folder=ROOT / "s18"):
    start, *rows, end = lines(folder / (name + ".jsonl"))
    require(start["mode"] == "begin" and end["mode"] == "end", "missing boundaries")
    require(all(start[k] == end[k] for k in ["pipeline", "epoch"]), "changed snapshot")
    require(start["n"] == len(items), "fixture size")
    expected = list(schedule(items, name == "followup"))
    actual = [(r["id"], r["mode"], r.get("strategy"), r.get("expansion")) for r in rows]
    require(actual == expected, "missing, out-of-order or duplicated sample")
    for row in rows:
        require("error" not in row, "failed request: " + row["id"])
        require(sorted(items[row["id"]].get("evidence", {})) == row["required"], "label mismatch")
        require(row["trace"] and row["ms"] >= 0, "invalid trace or latency")
        legs = LEGS if row["mode"] == "rank" else ("selected",) if row["mode"] == "preview" else ()
        for leg in legs:
            require(leg in row, "missing ranking")
            ranking = row[leg]
            require(len(ranking["docs"]) <= 5, "ranking exceeds top five")
            for doc, pos in ranking["match"].items():
                require(doc in row["required"] and 1 <= pos <= len(ranking["docs"]) <= 5
                        and ranking["docs"][pos - 1] == doc, "bad match")
    return start, rows


def ranks(rows):
    positive = [r for r in rows if r["mode"] == "rank" and r["required"]]
    counts = {}
    for leg in LEGS:
        match = [r[leg]["match"] for r in positive]
        ids = {r["id"] for r in positive if r[leg]["match"]}
        counts[leg] = ids
        full = sum(len(m) == len(r["required"]) for m, r in zip(match, positive))
        mrr = sum(1 / min(m.values()) for m in match if m) / len(positive)
        recall = sum(len(m) / len(r["required"]) for m, r in zip(match, positive)) / len(positive)
        print(f"{leg:8} n={len(positive)} hit={len(ids)} full={full} mrr={mrr:.4f} recall={recall:.4f}")
    print("gains", sorted(counts["ranked"] - counts["fused"]))
    print("losses", sorted(counts["fused"] - counts["ranked"]))
    print("misses", sorted({r["id"] for r in positive} - counts["ranked"]))
    print("rerank", Counter(r["rerank"] for r in rows if r["mode"] == "rank"))


def inspect(rows, mode):
    for r in rows:
        if r["mode"] != mode:
            continue
        if mode == "rank":
            if r["id"] in {"K09", "X04", "C03", "M01", "H02", "J19"}:
                print(r["id"], *(r[k]["match"] for k in LEGS))
        elif mode == "preview":
            print(r["id"], r["expansion"], r["selected"]["match"], r["ms"])
        else:
            steps = ",".join(s["action"] for s in r.get("steps", []))
            print(r["id"], r.get("strategy", ""), r["outcome"], r["reason"], r["docs"],
                  "table" if r.get("inherited") else "", "degraded" if r["degraded"] else "", steps, r["ms"])
    if mode == "preview":
        for key in ("K09", "M01"):
            for expansion in ("NONE", "MULTI_QUERY"):
                group = [r for r in rows if r["mode"] == mode and r["id"] == key and r["expansion"] == expansion]
                hits = sum(bool(r["selected"]["match"]) for r in group)
                print(key, expansion, f"{hits}/{len(group)}", "median ms", round(median(r["ms"] for r in group), 3))


def history():
    for report in ("dev-v25", "regression-v25", "blind-v25"):
        for r in load_json("s17/" + report + ".json")["rows"]:
            if not r["passed"] or (r["judgment"] and not r["judgment"]["passed"]):
                print(r["example"], r["reason"], r["firstRank"], r["retrieved"], r["steps"])
    cuts = load_json("splits.json")
    matched = {c["strategy"]: {r["id"] for r in c["cases"] if r["match"]} for c in cuts}
    for c in cuts:
        ids = matched[c["strategy"]]
        print(c["strategy"], c["chunks"], len(ids), sorted(ids - matched["structured"]),
              sorted(matched["structured"] - ids))
    for file in ("judge-panels", "judge-v2.1", "judge-v2.2"):
        panels = lines("s17/" + file + ".jsonl")
        errors = Counter(p["case"] for p in panels if p["expected"] != p["passed"])
        print(file, len(panels) - sum(errors.values()), "/", len(panels), errors)


def latency():
    data = lines("s17/soak.jsonl")
    actual = [r for r in data if r.get("type") == "sample"]
    report = load_json("s17/soak-summary.json")
    require(len(actual) + report["skipped"] == report["planned"], "soak accounting")
    for name, rows in [("all", actual), ("observedHits", [r for r in actual if r["cached"]]),
                       ("fresh", [r for r in actual if r["fresh"]])]:
        values = sorted(r["ms"] for r in rows)
        p95 = values[ceil(len(rows) * .95) - 1]
        require(p95 == report[name]["p95"], "p95 mismatch")
        print(name, "n", len(rows), "strict", sum(r["ok"] for r in rows), "p95", p95)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", choices=("rank", "answer", "preview", "strategy", "history", "latency", "all"))
    parser.add_argument("--folder", type=Path, default=ROOT / "s18",
                        help="Directory containing paired.jsonl and followup.jsonl. History uses the original archive.")
    args = parser.parse_args()
    view = args.view
    fixture = prepare()
    meta, primary = read_stage("paired", fixture, args.folder.resolve())
    again, follow = read_stage("followup", fixture, args.folder.resolve())
    require(all(meta[k] == again[k] for k in ["epoch", "pipeline"]), "different snapshots")
    rows = primary + follow
    require(len({r["trace"] for r in rows}) == len(rows), "duplicate trace")
    print(meta["pipeline"], "epoch", meta["epoch"], Counter(r["mode"] for r in rows))
    if view in ("rank", "all"):
        ranks(rows)
    for kind in ("rank", "answer", "preview", "strategy"):
        if view in (kind, "all"):
            inspect(rows, kind)
    if view in ("history", "all"):
        history()
    if view in ("latency", "all"):
        latency()
