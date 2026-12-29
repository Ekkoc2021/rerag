"""Recompute results locally with the Python standard library. No model credentials needed."""

import json
import sys
from pathlib import Path
from statistics import mean, median

ROOT = Path(__file__).resolve().parent


def read(name):
    return json.loads((ROOT / (name + ".json")).read_text("utf8"))


def rows(name):
    return [
        json.loads(s)
        for s in (ROOT / f"reports/{name}.jsonl").read_text("utf8").splitlines()
    ]


def check(condition, reason):
    if not condition:
        raise ValueError(reason)


def summarize(results, labels):
    check(
        len(results) == len(labels) and {x["key"] for x in results} == set(labels),
        "query set",
    )
    for method in results[0]["ranks"]:
        bad = []
        rr = []
        for x in results:
            hits = x["ranks"][method]
            check(len(set(hits)) == len(hits), method)
            required = labels[x["key"]]
            rr.append(next((1 / i for i, h in enumerate(hits, 1) if h in required), 0))
            if not set(required) <= set(hits[:3]):
                bad.append(x["key"])
        print(
            method,
            len(rr) - len(bad),
            "/",
            len(rr),
            "full@3, MRR@5",
            round(mean(rr), 3),
            "miss",
            ",".join(sorted(bad)[:7]),
        )


def review30():
    corpus = read("school")
    header, *results = rows("stage30")
    ids = [d["id"] + f"-{i}" for d in corpus["docs"] for i in (1, 2, 3)]
    check(header["ids"] == ids, "index")
    bg = rows("background30")
    check([r["id"] for r in bg] == [d["id"] for d in corpus["docs"]], "context")
    for x, q in zip(results, corpus["queries"], strict=True):
        check(x["q"] == q["q"] and x["key"] == q["key"], "question")
        for method, v in x["ranks"].items():
            check(len(v) == 5 and set(v) <= set(ids), method)
        check(set(x["ranks"]["mmr"]) <= set(x["pool"]), "pool")
    print(
        "context tokens",
        sum(x["usage"]["total_tokens"] for x in bg),
        "index ms",
        header["buildMs"],
        "median ms",
        median(x["ms"] for x in results),
    )
    summarize(results, read("school.labels"))


STAGES = {"30": review30}
if __name__ == "__main__":
    for stage in sys.argv[1:] or STAGES:
        STAGES[stage]()
