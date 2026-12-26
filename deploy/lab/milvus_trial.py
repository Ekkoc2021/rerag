"""Host-side read/write trial using a private demo export. No documents leave the host."""

import gzip
import json
import sys
import time
import uuid
from pathlib import Path
from urllib.request import Request, urlopen

BASE = "http://127.0.0.1:19531/v2/vectordb/"
NAME = "rerag_" + uuid.uuid4().hex[:12]


def call(op, **data):
    body = json.dumps({"collectionName": NAME, **data}).encode()
    req = Request(BASE + op, body, {"Content-Type": "application/json"})
    with urlopen(req, timeout=40) as resp:
        result = json.load(resp)
    if result.get("code") != 0:
        raise ValueError((op, result.get("code"), result.get("message", "")[:100]))
    return result.get("data")


def embed(questions):
    token = Path("/etc/rerag/demo/lab.embedding.key").read_text().strip()
    body = json.dumps(
        {"model": "qwen3.7-text-embedding", "input": questions, "dimensions": 1024}
    ).encode()
    req = Request(
        "https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings",
        body,
        {"Authorization": "Bearer " + token, "Content-Type": "application/json"},
    )
    with urlopen(req, timeout=45) as response:
        vectors = json.load(response)["data"]
    assert len(vectors) == len(questions)
    return [v["embedding"] for v in sorted(vectors, key=lambda v: v["index"])]


def run():
    with gzip.open(sys.argv[1], "rt") as stream:
        sources = [json.loads(s) for i, s in enumerate(stream) if i % 2]
    sources = [s for s in sources if not s["withdrawn"] and "vector" in s]
    assert len(sources) == 2005 and all(s["documentVersion"] == 1 for s in sources)
    cases = [json.loads(x) for x in Path("cases.jsonl").read_text().splitlines()]
    rows = [
        {"id": i + 1, "vector": s["vector"], "doc": s["chunkId"].split(":")[0]}
        for i, s in enumerate(sources)
    ]
    for start in range(0, len(rows), 100):
        call("entities/insert", data=rows[start : start + 100])
    opts = {"consistencyLevel": "Strong", "outputFields": ["doc"], "limit": 5}
    for _ in range(20):
        if call("entities/search", data=[rows[0]["vector"]], **opts):
            break
        time.sleep(1)
    scores = []
    for start in range(0, len(cases), 10):
        group = cases[start : start + 10]
        for case, vector in zip(group, embed([c["question"] for c in group])):
            allowed = case["eligible"]
            expr = "doc in " + json.dumps(allowed) if allowed else "id < 0"
            hits = call("entities/search", data=[vector], filter=expr, **opts)
            matched = {}
            for pos, hit in enumerate(hits, 1):
                source = sources[int(hit["id"]) - 1]
                doc = source["chunkId"].split(":")[0]
                assert doc in allowed
                if doc in case.get("evidence", {}) and case["evidence"][doc] in source["text"]:
                    matched.setdefault(doc, pos)
            scores.append({"id": case["id"], "match": matched, "hits": len(hits)})
    call("entities/delete", filter="id == 1")
    for _ in range(20):
        if not call("entities/query", filter="id == 1", consistencyLevel="Strong"):
            break
        time.sleep(0.5)
    else:
        raise ValueError("withdrawal did not propagate")
    rr = [
        1 / min(c["match"].values()) if c["match"] else 0
        for c in scores
        if not c["id"].startswith("N")
    ]
    print(
        json.dumps(
            {
                "vectors": len(rows),
                "withdrawn": True,
                "hit5": round(sum(bool(x) for x in rr) / len(rr), 4),
                "mrr5": round(sum(rr) / len(rr), 4),
                "cases": scores,
            }
        )
    )


if __name__ == "__main__":
    call(
        "collections/create",
        dimension=1024,
        metricType="COSINE",
        autoID=False,
        params={"enableDynamicField": True, "consistencyLevel": "Strong"},
    )
    try:
        run()
    finally:
        call("collections/drop")
