"""Stage 18. Standard library only. The lab host reads credentials locally."""
import argparse
import json
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import ProxyHandler, Request, build_opener

BASE = "http://127.0.0.1:18080/api/v1"
CLIENT = build_opener(ProxyHandler({}))
USERS = {"course": "learner", "care": "care", "retail": "shop", "review": "reviewer",
         "staff": "staff", "retail,care": "operator", "retail,care,staff": "supervisor"}
EXTRA = {"H02", "H14", "H16", "H22", "J12", "J14", "J15", "J19", "J21", "J23"}
LEGS = ("lexical", "dense", "fused", "ranked")


def prepare():
    root = Path(__file__).resolve().parents[1] / "evaluation/lab"
    result = {}
    for name in ("cases", "holdout-v1", "holdout-v2"):
        for line in (root / (name + ".jsonl")).read_text(encoding="utf-8-sig").splitlines():
            row = json.loads(line)
            if name == "cases" or row["id"] in EXTRA:
                result[row["id"]] = {k: row[k] for k in ("question", "refuse", "dimensions",
                                                         "grantedSpaces", "asOf", "evidence") if k in row}
    if len(result) != 70 or not EXTRA.issubset(result):
        raise ValueError("Unexpected fixture")
    return result


def timestamp():
    return datetime.now(tz=timezone.utc).isoformat()  # noqa: UP017 - the lab host runs Python 3.10


def emit(**fields):
    print(json.dumps(fields, ensure_ascii=False, separators=(",", ":"), allow_nan=False), flush=True)


def request(tokens, actor, path, body=None, *, agent=False):
    headers = {"Content-Type": "application/json", "X-User-Id": actor,
               "Authorization": "Bearer " + tokens[actor]}
    if agent:
        headers["X-Rerag-Agent"] = "course-guide@1"
    # Body has only request fields. Keep the answer key out of the answering pipeline.
    data = None if body is None else json.dumps(body).encode()
    with CLIENT.open(Request(BASE + path, data=data, headers=headers), timeout=145) as response:
        return json.load(response)


def ranking(hits, gold):
    positions = {}
    docs = []
    for i, hit in enumerate(hits[:5], 1):
        doc = hit["chunkId"].split(":", 1)[0]
        docs.append(doc)
        if doc in gold and hit["documentVersion"] == 1 and gold[doc] in hit["text"]:
            positions.setdefault(doc, i)
    return {"docs": docs, "match": positions}


def measure(tokens, key, item, mode, strategy=None, expansion=None):
    actor = USERS[",".join(item.get("grantedSpaces", ["course"]))]
    body = {"question": item["question"], "dimensions": item.get("dimensions", {}),
            "asOf": item.get("asOf", "2026-06-01T00:00:00Z")}
    gold = item.get("evidence", {})
    row = {"id": key, "mode": mode, "required": sorted(gold)}
    if strategy:
        row.update(strategy=strategy, expansion=expansion)
    start = time.perf_counter()
    try:
        if mode == "rank":
            response = request(tokens, actor, "/lab/rank", body)
            ranks = response["rankings"]
            row.update(trace=response["runId"], vector=ranks["vectorAvailable"], rerank=ranks["rerankStatus"])
            for leg in LEGS:
                row[leg] = ranking(ranks[leg], gold)
        elif mode in ("preview", "strategy"):
            generate = "true" if mode == "strategy" else "false"
            path = f"/lab/experiment?strategy={strategy}&expansion={expansion}&generate={generate}"
            result = request(tokens, actor, path, body)
            row.update(trace=result["runId"], steps=result["decisions"])
            if mode == "strategy":
                reply = result["response"]
                row.update(outcome=reply["outcome"], reason=reply.get("refusalReason"), degraded=reply["degraded"],
                           docs=[c["chunkId"].split(":", 1)[0] for c in reply["citations"]])
            else:
                row["selected"] = ranking(result["hits"], gold)
        elif mode == "answer":
            answer = request(tokens, actor, "/answers", body, agent=True)
            citations = answer["citations"]
            row.update(trace=answer["traceId"], outcome=answer["outcome"], reason=answer.get("refusalReason"),
                       degraded=answer["degraded"], cached=answer["cached"], rounds=answer["rounds"],
                       expectedRefusal=item.get("refuse"),
                       docs=[c["chunkId"].split(":", 1)[0] for c in citations],
                       inherited=any("表格说明（原文" in c["text"] for c in citations))
        else:
            raise ValueError("Unsupported mode")
    except HTTPError as failure:
        row["error"] = "HTTP_" + str(failure.code)
        failure.close()
    except (TimeoutError, URLError, OSError, KeyError, TypeError, ValueError) as failure:
        row["error"] = type(failure).__name__
    row["ms"] = round(1000 * (time.perf_counter() - start), 2)
    emit(**row)
    return row.get("error")


def schedule(items, repeat):
    if repeat:
        # Reverse the first pair, then alternate order to reduce systematic warm-up bias.
        for order in (("MULTI_QUERY", "NONE"), ("NONE", "MULTI_QUERY"), ("MULTI_QUERY", "NONE")):
            for key in ("K09", "M01"):
                for expansion in order:
                    yield key, "preview", "ADVANCED", expansion
        for key in ("K09", "X04"):
            for strategy in ("NAIVE", "ADVANCED", "RERAG", "SELF_RAG", "CRAG", "ADAPTIVE", "AGENTIC"):
                yield key, "strategy", strategy, "NONE"
        return
    for key in items:
        yield key, "rank", None, None
    for key in ("K09", "K15", "M01", "X04"):
        for expansion in ("NONE", "REWRITE", "MULTI_QUERY", "HYDE"):
            yield key, "preview", "ADVANCED", expansion
    for key in ("K09", "K15", "X04", "H02", "H14", "H16", "H22", "J12", "J14", "J15", "J19", "J21", "J23"):
        yield key, "answer", None, None


def run(items, repeat=False):
    tokens = dict(line.split("=", 1) for line in Path("/etc/rerag/demo/lab.users").read_text().splitlines()
                  if "=" in line)
    before = request(tokens, "curator", "/quality")
    emit(mode="begin", utc=timestamp(), epoch=before["epoch"],
         pipeline=before["pipeline"], n=len(items))
    errors = 0
    for key, mode, strategy, expansion in schedule(items, repeat):
        error = measure(tokens, key, items[key], mode, strategy, expansion)
        errors = errors + 1 if error else 0
        if error == "HTTP_429" or errors >= 3:
            raise SystemExit("Stopped. Preserve the partial stream, inspect errors before retrying.")
        time.sleep(.4)
    after = request(tokens, "curator", "/quality")
    emit(mode="end", utc=timestamp(), epoch=after["epoch"], pipeline=after["pipeline"])
    if (before["epoch"], before["pipeline"]) != (after["epoch"], after["pipeline"]):
        raise SystemExit("Knowledge or pipeline changed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    cmd = parser.add_mutually_exclusive_group(required=True)
    cmd.add_argument("--prepare", action="store_true")
    cmd.add_argument("--run", action="store_true")
    cmd.add_argument("--repeat", action="store_true")
    args = parser.parse_args()
    if args.prepare:
        print(json.dumps(prepare(), ensure_ascii=False))
    else:
        run(json.load(sys.stdin), args.repeat)
