"""Validate the synthetic index benchmark, independently regenerate ground truth and report recall."""
import argparse
import hashlib
import json
import math
from pathlib import Path
from statistics import median

from ann18 import COUNT, DIM, REPEATS, SEED, TESTS, K, samples

ROOT = Path(__file__).resolve().parents[1] / "evaluation/lab/reports/s18"


def require(ok, msg):
    if not ok:
        raise ValueError(msg)


def check(file, digest, gold):
    first, *rows, last = [json.loads(s) for s in file.read_text(encoding="utf-8-sig").splitlines()]
    require(first["mode"] == "begin" and last["mode"] == "end", "run did not finish")
    require(first["digest"] == digest, "input changed between runs")
    expected = {"size": COUNT, "dimensions": DIM, "seed": SEED, "k": K, "queries": TESTS, "repeats": REPEATS}
    require(all(first[key] == value for key, value in expected.items()), "experiment changed")
    created = [r["name"] for r in rows if r["mode"] == "creating"]
    removed = [r["name"] for r in rows if r["mode"] == "removed"]
    require(len(set(created)) == 2 and created == removed, "missing collection cleanup")
    print(file.name, first.get("consistency", "Strong"), first["utc"])
    queries = [r for r in rows if r["mode"] == "query"]
    require(len(queries) == TESTS * REPEATS * 6, "incomplete run")
    for kind, widths in (("HNSW", (10, 32, 128)), ("IVF_FLAT", (1, 8, 64))):
        ready = False
        for row in rows:
            if row.get("kind") != kind:
                continue
            if row["mode"] == "index":
                detail = row["detail"]
                if (detail["indexType"] == kind and detail["indexedRows"] == COUNT
                        and detail["totalRows"] == COUNT and detail["metricType"] == "COSINE"
                        and row["state"] == "LoadStateLoaded"):
                    ready = True
            if row["mode"] == "query":
                require(ready, "query before index ready")
        for width in widths:
            group = [r for r in queries if r["kind"] == kind and r["width"] == width]
            pairs = {(r["q"], r["repeat"]) for r in group}
            expected_pairs = {(q, n) for q in range(TESTS) for n in range(REPEATS)}
            require(len(group) == len(pairs) and pairs == expected_pairs, "missing or duplicate neighbor list")
            for row in group:
                found = set(row["found"])
                require(len(found) == len(row["found"]) == K and min(found) >= 0 and max(found) < COUNT,
                        "invalid neighbors")
                truth = gold[row["q"]]
                require(row["exact"] == truth and row["hits"] == len(found.intersection(truth)), "bad gold/hits")
            times = sorted(r["ms"] for r in group)
            hits = sum(r["hits"] for r in group)
            total = K * len(group)
            worst = min(group, key=lambda r: r["hits"])
            rounds = [sum(r["hits"] for r in group if r["repeat"] == n) for n in range(REPEATS)]
            print(kind, width, f"{hits}/{total} ({hits/total:.2%})", "median", round(median(times), 3),
                  "p95", times[math.ceil(.95 * len(times)) - 1], "worst", worst["q"], worst["hits"], rounds)
    if any(row["mode"] == "before_load" for row in rows) or file.name == "ann-index-first.jsonl":
        check_pairs(rows, gold)


def check_pairs(rows, gold):
    pairs = [r for r in rows if r["mode"] == "pair"]
    require(len(pairs) == 24, "incomplete paired timing run")
    same = 0
    for kind, width in (("HNSW", 10), ("IVF_FLAT", 1)):
        events = [row for row in rows if row.get("kind") == kind]
        before = next(i for i, r in enumerate(events) if r["mode"] == "before_load")
        require(events[before]["detail"]["indexedRows"] == COUNT and
                before < next(i for i, r in enumerate(events) if r["mode"] == "ready"), "early load")
        for q in (2, 6, 19):
            group = [r for r in pairs if r["kind"] == kind and r["q"] == q]
            require([r["consistency"] for r in group] == ["Strong", "Bounded", "Bounded", "Strong"],
                    "unpaired levels")
            require(all(r["width"] == width and r["exact"] == gold[q] and len(set(r["found"])) == K
                        for r in group), "invalid paired query")
            same += len({tuple(r["found"]) for r in group}) == 1
    print("same neighbor order across consistency settings:", same, "/ 6")
    for level in ("Strong", "Bounded"):
        times = [row["ms"] for row in pairs if row["consistency"] == level]
        print(level, len(times), "paired median ms", round(median(times), 3))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("files", type=Path, nargs="*", default=[ROOT / "ann-flush.jsonl", ROOT / "ann-bounded.jsonl",
                                                                ROOT / "ann-index-first.jsonl"])
    parser.add_argument("--strict-digest", action="store_true", help="Require identical raw floating point encodings")
    args = parser.parse_args()
    points, questions, answers = samples()
    fingerprint = hashlib.sha256(json.dumps([points, questions]).encode()).hexdigest()
    with args.files[0].open(encoding="utf-8-sig") as data:
        original = json.loads(data.readline())["digest"]
    # gauss() uses platform math functions. Always compare every exact neighbor ID, even on a digest match.
    if fingerprint != original:
        require(not args.strict_digest, "raw input digest differs")
        print("Raw float digest differs from host. Validating regenerated exact top-k IDs for every query.")
    for file in args.files:
        check(file, original, answers)
