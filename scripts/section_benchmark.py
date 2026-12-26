"""A reproducible section-retrieval stress set. No teacher answers or raw texts in reports."""

import argparse
import hashlib
import json
import math
import re
import statistics
import time
from collections import Counter

from analyze_diagnostics import local_chunks
from check_knowledge import chunk_blocks, collect, parse
from lab import LAB, Failure, api, course_text

COUNT = 300


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def samples():
    local_chunks()  # refuse drift from the published version
    pool = {}
    for key, (p, meta) in collect().items():
        if meta["knowledgeSpace"] != "course":
            continue
        content = course_text(p.read_text("utf-8-sig"))
        blocks = parse(p.name, content, course=True)
        for part in chunk_blocks(key, blocks):
            path = tuple(part.headingPath)
            if not path:
                continue
            parts = [
                re.sub(r"^[0-9.、\s]+", "", x).strip()
                for x in path
                if x.lower()
                not in {
                    "java",
                    "yaml",
                    "xml",
                    "json",
                    "markdown",
                    "text",
                    "plaintext",
                    "bash",
                    "sql",
                    "properties",
                }
            ]
            if not parts or len(parts[-1]) < 3:
                continue
            question = "课程中关于" + " / ".join(parts[-2:]) + "的主要内容是什么？"
            if (
                len(question) > 180
                or "http" in question
                or re.search(r"(sk-|[A-Za-z0-9]{25})", question)
            ):
                continue
            group = pool.setdefault(question, {"ids": set(), "docs": set()})
            group["ids"].add(key + ":" + part.chunkId)
            group["docs"].add(key)
    unique = [(q, info) for q, info in pool.items() if len(info["docs"]) == 1]
    unique.sort(key=lambda x: digest(x[0]))
    if len(unique) < COUNT:
        raise ValueError("too few unique sections: " + str(len(unique)))
    return unique[:COUNT]


def run(target, dry):
    selected = samples()
    print(
        "unique",
        len(selected),
        dict(Counter(next(iter(g["docs"])) for _, g in selected)),
        flush=True,
    )
    if dry:
        return
    rows = []
    with target.with_suffix(".jsonl").open("x", encoding="utf8") as fp:
        for i, (question, group) in enumerate(selected, 1):
            row = {
                "id": f"S{i:03}",
                "fingerprint": digest(question),
                "doc": next(iter(group["docs"])),
            }
            start = time.monotonic()
            try:
                result = api(
                    "/lab/rank",
                    "learner",
                    {"question": question, "dimensions": {}, "asOf": "2026-06-01T00:00:00Z"},
                )
                row["run"] = result["runId"]
                for mode in ("lexical", "dense", "fused", "ranked"):
                    row[mode] = next(
                        (
                            j
                            for j, hit in enumerate(result["rankings"][mode][:5], 1)
                            if hit["chunkId"] in group["ids"] and hit["documentVersion"] == 1
                        ),
                        0,
                    )
            except Failure as error:
                row["error"] = str(error)
            elapsed = time.monotonic() - start
            row["ms"] = round(elapsed * 1000)
            rows.append(row)
            fp.write(json.dumps(row) + "\n")
            fp.flush()
            if i % 50 == 0:
                print("done", i, "errors", sum("error" in x for x in rows), flush=True)
            if len(rows) >= 5 and all("error" in r for r in rows[-5:]):
                raise RuntimeError("stop after five errors")
            time.sleep(max(0, 0.64 - elapsed))
    times = sorted(row["ms"] for row in rows)
    summary = {
        "n": len(rows),
        "errors": sum("error" in x for x in rows),
        "p50ms": statistics.median(times),
        "p95ms": times[math.ceil(0.95 * len(times)) - 1],
    }
    for mode in ("lexical", "dense", "fused", "ranked"):
        ranks = [r[mode] for r in rows if r.get(mode)]
        summary[mode] = {
            "hits": len(ranks),
            "hit5": round(len(ranks) / len(rows), 4),
            "mrr5": round(sum(1 / v for v in ranks) / len(rows), 4),
        }
    target.write_text(json.dumps(summary, indent=2) + "\n", "utf8")
    print(summary)
    if summary["errors"]:
        raise SystemExit(1)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--name", default="sections")
    args = parser.parse_args()
    if not args.name.replace("-", "").isalnum():
        parser.error("invalid name")
    run(LAB / "reports" / (args.name + ".json"), args.dry_run)
