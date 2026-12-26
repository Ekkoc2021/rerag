"""Exercise the deployed submission worker, query strategies and vector projection."""

import argparse
import json
import time
import uuid
from concurrent.futures import ThreadPoolExecutor

from evaluate import OUT, score
from lab import Failure, api, cases, query


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def jobs():
    result = {}
    token = uuid.uuid4().hex[:10]
    topic = "白鹭会议室"
    test = (
        "# 验收材料\n\n"
        + (("联调讨论的地点为" + topic + "，到达时向值班同事登记。") * 6 + "\n\n") * 9
    )
    payload = {
        "filename": "check.md",
        "version": 1,
        "knowledgeSpace": "course",
        "content": test,
        "trustLevel": "OFFICIAL",
        "dimensions": {},
    }
    request = {"question": "联调讨论的地点", "dimensions": {}, "asOf": "2026-06-01T00:00:00Z"}
    before = query(cases(["B01"])[0])
    first = api("/answers", *before)
    require(first["outcome"] == "ANSWER_READY", "warmup was refused")
    second = api("/answers", *before)
    require(second["cached"] and second["answer"] == first["answer"], "no cache hit")
    result["warmHit"] = True
    published = []
    try:
        for name in ("FIXED", "RECURSIVE", "STRUCTURED", "PARENT", "SEMANTIC"):
            doc = "accept-" + token + "-" + name.lower()
            body = dict(payload, documentId=doc)
            path = "/platform/jobs?strategy=" + name
            ticket = api(path, "curator", body)
            require(api(path, "curator", body)["id"] == ticket["id"], "not idempotent")
            for _ in range(120):
                item = next(r for r in api("/platform/jobs", "curator") if r["id"] == ticket["id"])
                if item["state"] in ("DONE", "FAILED"):
                    break
                time.sleep(1)
            if item["state"] != "DONE":
                raise RuntimeError((name, item["state"], item["error"]))
            published.append(doc)
            hits = api("/lab/rank", "learner", request)["rankings"]["ranked"]
            require(
                any(
                    h["chunkId"].startswith("accept-" + token + "-") and topic in h["text"]
                    for h in hits
                ),
                "missing release",
            )
            result[name] = {k: item[k] for k in ("chunks", "attempts", "state")}
            print(name, result[name], flush=True)
        after = api("/answers", *before)
        require(not after["cached"], "stale hit")
        result["invalidated"] = True
    finally:
        for doc in published:
            api("/documents/" + doc + "?version=1", "curator", method="DELETE")
    hits = api("/lab/rank", "learner", request)["rankings"]["ranked"]
    require(
        not any(h["chunkId"].startswith("accept-" + token + "-") for h in hits), "withdrawal failed"
    )
    result["withdrawn"] = len(published)
    return result


def vector():
    release = api("/platform/vectors", "curator", {}, timeout=480)
    print(release, flush=True)
    data = [
        sample((case, "RERAG", "NONE", "MILVUS")) for case in cases(["B01", "B04", "N01", "M01"])
    ]
    require(all("error" not in row for row in data), "vector request failed")
    require(all(row["ok"] for row in data if row["id"] == "N01"), "refusal mismatch")
    require(any(row["ok"] for row in data if row["id"] in ("B01", "B04")), "no supported answer")
    return {"release": release, "samples": data}


def sample(args):
    case, strategy, expansion, backend = args
    actor, payload = query(case)
    result = {"id": case["id"], "strategy": strategy, "expansion": expansion, "backend": backend}
    start = time.monotonic()
    try:
        response = api(
            "/answers",
            actor,
            payload,
            options={"Strategy": strategy, "Expansion": expansion, "Backend": backend},
            info=result,
        )
        result.update(
            trace=response["traceId"],
            outcome=response["outcome"],
            reason=response["refusalReason"],
            cached=response["cached"],
            degraded=response["degraded"],
            rounds=response["rounds"],
        )
        if case.get("refuse"):
            result["ok"] = not response["answer"] and response["refusalReason"] == case["refuse"]
        else:
            result["ok"] = (
                response["outcome"] == "ANSWER_READY" and score(case, response["citations"])["all"]
            )
    except Failure as error:
        result["error"] = str(error)
    result["ms"] = round((time.monotonic() - start) * 1000)
    print(
        result["id"],
        strategy,
        expansion,
        backend,
        result.get("outcome", result.get("error")),
        flush=True,
    )
    return result


def policies():
    items = cases(["K03", "C03", "M01", "X01", "B01", "B04", "N01", "N07"])
    plans = [
        (c, s, "NONE", "ELASTICSEARCH")
        for s in ["NAIVE", "ADVANCED", "SELF_RAG", "CRAG", "ADAPTIVE", "AGENTIC", "RERAG"]
        for c in items
    ]
    plans.extend(
        (c, "ADVANCED", x, "ELASTICSEARCH")
        for x in ("HYDE", "MULTI_QUERY")
        for c in cases(["K03", "M01", "B01"])
    )
    with ThreadPoolExecutor(3) as pool:
        return list(pool.map(sample, plans))


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("action", choices=["jobs", "vector", "policies"])
    cli.add_argument("--name", required=True)
    args = cli.parse_args()
    if not args.name.replace("-", "").isalnum():
        cli.error("bad name")
    target = OUT / (args.name + ".json")
    if target.exists():
        cli.error("choose a new name")
    value = {"jobs": jobs, "vector": vector, "policies": policies}[args.action]()
    target.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", "utf8")
    if isinstance(value, list) and any(
        "error" in row or row["id"].startswith("N") and not row["ok"] for row in value
    ):
        raise SystemExit(1)
