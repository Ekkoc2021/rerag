"""Evaluate an immutable lab run. Labels stay client-side. No API key or course text in reports."""

import argparse
import json
import statistics
import time
from concurrent.futures import ThreadPoolExecutor
from math import ceil

from lab import LAB, Failure, api, cases, query

OUT = LAB / "reports"


def score(case, hits):
    gold = case.get("evidence", {})
    matches = {}
    order = []
    for i, hit in enumerate(hits[:5], 1):
        key = hit["chunkId"].split(":")[0]
        order.append([key, hit["sourceAnchor"], hit["documentVersion"]])
        if key in gold and gold[key] in hit["text"] and hit["documentVersion"] == 1:
            matches.setdefault(key, i)
    result = {"ranking": order}
    # Keep the historical top-five score stable while retaining additional source locators for review.
    if len(hits) > 5:
        result["additionalReferences"] = [
            [h["chunkId"].split(":")[0], h["sourceAnchor"], h["documentVersion"]] for h in hits[5:]
        ]
    if gold:
        result.update(
            rr=1 / min(matches.values()) if matches else 0,
            all=len(matches) == len(gold),
            matched=list(matches),
        )
    return result


def measure(case, mode, expansion, preview=False):
    user, payload = query(case)
    tick = time.monotonic()
    row = {"id": case["id"], "mode": mode, "expansion": expansion}
    try:
        if mode == "rank":
            r = api("/lab/rank", user, payload)
            data = r["rankings"]
            row.update(run=r["runId"], vector=data["vectorAvailable"], rerank=data["rerankStatus"])
            for k in ("lexical", "dense", "fused", "ranked"):
                row[k] = score(case, data[k])
        else:
            if mode == "answers":
                resp = api("/answers", user, payload)
            elif mode == "diagnose":
                result = api("/lab/diagnose", user, payload)
                row["diagnostic"] = result["diagnostic"]
                resp = result["response"]
            else:
                path = f"/lab/experiment?strategy={mode}&expansion={expansion}"
                result = api(path, user, payload)
                row["decisions"] = result["decisions"]
                resp = result["response"]
            row.update(
                run=resp["traceId"],
                outcome=resp["outcome"],
                reason=resp["refusalReason"],
                degraded=resp["degraded"],
                cached=resp["cached"],
                rounds=resp["rounds"],
                citations=score(case, resp["citations"]),
            )
            if "refuse" in case:
                row["refusalMatch"] = resp["refusalReason"] == case["refuse"] and not resp["answer"]
            else:
                row["answered"] = resp["outcome"] == "ANSWER_READY"
            if preview and row.get("answered"):
                # Opt-in terminal preview only. Neither answers nor drafts enter the JSONL file.
                print(case["id"], json.dumps(resp["answer"], ensure_ascii=False), flush=True)
            # Numeric amounts are manually verified against the returned citation.
            if case["id"] in {"B01", "B04", "B05", "C03", "N01", "N02", "X01", "X04", "N07"}:
                row["observations"] = {
                    s: s in (resp["answer"] or "")
                    for s in ["30 GEL", "25 GEL", "evaluation/reports", "身份证件", "松针复核组"]
                }
    except (Failure, KeyError, TypeError) as exc:
        row["error"] = str(exc)[:70]
    row["ms"] = round(1000 * (time.monotonic() - tick))
    return row


def summarize(rows):
    vals = sorted(r["ms"] for r in rows)
    out = {
        "n": len(rows),
        "errors": sum("error" in r for r in rows),
        "p50ms": statistics.median(vals),
        "p95ms": vals[ceil(0.95 * len(vals)) - 1],
    }
    positive = [r for r in rows if not r["id"].startswith("N")]
    negative = [r for r in rows if r["id"].startswith("N")]
    if rows[0]["mode"] == "rank":
        out["denseOK"] = sum(r.get("vector", False) for r in rows)
        if positive:
            for k in ("lexical", "dense", "fused", "ranked"):
                rr = [r.get(k, {}).get("rr", 0) for r in positive]
                out[k] = {
                    "hit@5": round(sum(x > 0 for x in rr) / len(rr), 4),
                    "mrr@5": round(sum(rr) / len(rr), 4),
                    "all@5": sum(r.get(k, {}).get("all", False) for r in positive),
                    "n": len(rr),
                }
    else:
        out.update(
            answerable=len(positive),
            answered=sum(r.get("answered", False) for r in positive),
            fullCitations=sum(r.get("citations", {}).get("all", False) for r in positive),
            negatives=len(negative),
            refusalMatches=sum(r.get("refusalMatch", False) for r in negative),
            cached=sum(r.get("cached", False) for r in rows),
            degraded=sum(r.get("degraded", False) for r in rows),
        )
    return out


def main():
    p = argparse.ArgumentParser()
    p.add_argument(
        "mode",
        choices=[
            "rank",
            "answers",
            "diagnose",
            "RERAG",
            "NAIVE",
            "ADVANCED",
            "SELF_RAG",
            "CRAG",
            "ADAPTIVE",
            "AGENTIC",
        ],
    )
    p.add_argument("ids", nargs="*")
    p.add_argument("--expansion", choices=["HYDE", "MULTI_QUERY", "NONE"], default="NONE")
    p.add_argument("--workers", type=int, choices=[1, 2, 4], default=1)
    p.add_argument("--name", default="")
    p.add_argument(
        "--preview",
        nargs="+",
        default=[],
        metavar="ID",
        help="print selected verified answers locally without writing them to the report",
    )
    args = p.parse_args()
    if not args.name.replace("-", "").replace("_", "").isalnum():
        p.error("supply a new --name made of letters, digits and hyphens")
    OUT.mkdir(exist_ok=True)
    items = cases(args.ids)
    preview = set(args.preview)
    if preview - {c["id"] for c in items} or (preview and args.mode == "rank"):
        p.error("preview IDs must be a subset of this answer run")
    rows = []
    with (
        (OUT / (args.name + ".jsonl")).open("x", encoding="utf8") as f,
        ThreadPoolExecutor(args.workers) as pool,
    ):
        for row in pool.map(
            lambda c: measure(c, args.mode, args.expansion, c["id"] in preview), items
        ):
            f.write(json.dumps(row, ensure_ascii=False) + "\n")
            f.flush()
            rows.append(row)
            if "error" in row or len(rows) % 10 == 0:
                print(row["id"], row.get("error", "ok"), flush=True)
    summary = summarize(rows)
    print(summary)
    (OUT / (args.name + ".json")).write_text(json.dumps(summary, indent=2) + "\n", "utf8")
    return int(bool(summary["errors"]))


if __name__ == "__main__":
    raise SystemExit(main())
