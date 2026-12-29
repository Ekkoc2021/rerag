"""Recompute reports without model credentials. Reject incomplete/mixed snapshots."""

import argparse
import json
import math
import statistics
from collections import defaultdict
from pathlib import Path


def read(path):
    return [json.loads(s) for s in Path(path).read_text("utf8").splitlines()]


def load(path):
    start, *rows, end = read(path)
    if not end.get("finished") or end["snapshot"] != start["snapshot"]:
        raise ValueError(f"Incomplete or changed snapshot in {path}")
    if len(rows) != start["planned"] or len(
        {(r["id"], r["variant"]) for r in rows}
    ) != len(rows):
        raise ValueError("Missing or duplicate events")
    return rows


def totals(rows):
    elapsed = sorted(r["ms"] for r in rows)
    return {
        "n": len(rows),
        "correct": sum(r["correct"] for r in rows),
        "complete": sum(
            not r["refsMissing"] and not r["id"].startswith("N") for r in rows
        ),
        "p50": round(statistics.median(elapsed)),
        "p95": round(elapsed[math.ceil(0.95 * len(rows)) - 1]),
        "calls": sum(r["calls"] for r in rows)
        if all("calls" in r for r in rows)
        else None,
        "tokens": sum(r["tokens"] for r in rows)
        if all(r.get("tokens") is not None for r in rows)
        else None,
        "cached": sum(bool(r.get("cached")) for r in rows),
        "degraded": sum(bool(r.get("degraded")) for r in rows),
        "errors": sum(r["status"] != 200 for r in rows),
    }


def summarize(paths):
    groups = defaultdict(list)
    for p in paths:
        for r in load(p):
            groups[r["variant"]].append(r)
    for name, rows in sorted(groups.items()):
        print(
            name,
            totals(rows),
            "failures",
            ",".join(r["id"] for r in rows if not r["correct"])[:320],
        )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("paths", nargs="+", type=Path)
    summarize(parser.parse_args().paths)
