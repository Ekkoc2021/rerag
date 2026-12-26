"""Check every returned candidate, including discarded lexical/vector hits, against the local manifest."""

import itertools
import json
from concurrent.futures import ThreadPoolExecutor

from check_knowledge import allowed, collect
from lab import LAB, USERS, api

SPACES = ["retail", "retail,care", "retail,care,staff", "staff", "review"]
DATES = ["2025-12-31T23:59:59Z", "2026-04-30T23:59:59Z", "2026-05-01T00:00:00Z"]
DIMENSIONS = [("north", "shop"), ("north", "app"), ("south", "shop"), ("north", "airport")]
QUESTIONS = [
    "营业厅月费？",
    "线上优惠？",
    "补卡费用？",
    "内部异常退订转给哪个组？",
    "新办需要什么材料？",
]


def exercise(item, docs):
    spaces, date, (region, channel), question = item
    body = {
        "asOf": date,
        "dimensions": {"region": region, "channel": channel},
        "question": question,
    }
    label = {**body, "grantedSpaces": spaces.split(",")}
    eligible = {k for k, (_, meta) in docs.items() if allowed(meta, label)}
    report = api("/lab/rank", USERS[spaces], body)
    rankings = report["rankings"]
    seen = set()
    for k in ["lexical", "dense", "fused", "ranked"]:
        for hit in rankings[k]:
            doc = hit["chunkId"].split(":")[0]
            if doc not in eligible or hit["documentVersion"] != 1:
                raise ValueError(f"unexpected candidate in run {report['runId']}")
            seen.add(doc)
    return {
        "user": USERS[spaces],
        "asOf": date,
        "region": region,
        "channel": channel,
        "query": question,
        "run": report["runId"],
        "eligible": sorted(eligible),
        "returned": sorted(seen),
        "vector": rankings["vectorAvailable"],
        "rerank": rankings["rerankStatus"],
    }


def main():
    docs = collect()
    jobs = list(itertools.product(SPACES, DATES, DIMENSIONS, QUESTIONS))
    jobs.sort(key=lambda x: x[1:])
    output = LAB / "reports" / "scope-matrix.jsonl"
    with (
        output.open(
            "x" if not output.exists() or output.stat().st_size else "w", encoding="utf8"
        ) as stream,
        ThreadPoolExecutor(2) as pool,
    ):
        for i, row in enumerate(pool.map(lambda job: exercise(job, docs), jobs), 1):
            stream.write(json.dumps(row, ensure_ascii=False) + "\n")
            stream.flush()
            if i % 50 == 0:
                print(i, "scope checks passed", flush=True)


if __name__ == "__main__":
    main()
