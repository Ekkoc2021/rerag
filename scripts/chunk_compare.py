"""Five splitters on the same source set. Only the isolated lab index may be used."""

import json
import math
import os
import re
import time
import uuid
from urllib import request

from check_knowledge import LAB, allowed, chunk_blocks, collect, parse
from lab import cases, course_text

ROOT = "http://127.0.0.1:19201/rerag-demo-evidence-"
client = request.build_opener(request.ProxyHandler({}))


def es(path, method="GET", data=None):
    nd = isinstance(data, str)
    headers = {
        "Authorization": "ApiKey " + os.environ["RERAG_DEMO_ES_KEY"],
        "Content-Type": "application/x-ndjson" if nd else "application/json",
    }
    body = None if data is None else (data if nd else json.dumps(data, ensure_ascii=False)).encode()
    with client.open(
        request.Request(ROOT + path, data=body, headers=headers, method=method), timeout=90
    ) as answer:
        return json.load(answer)


def window(text, size, overlap=0, recursive=False):
    if not 0 <= overlap < size:
        raise ValueError("Invalid window")
    start = 0
    while start < len(text):
        end = min(start + size, len(text))
        if recursive and end < len(text):
            for sep in ("\n\n", "\n", "。", " "):
                i = text.rfind(sep, start + size // 2, end)
                if i >= 0:
                    end = i + len(sep)
                    break
        if text[start:end].strip():
            yield text[start:end]
        if end == len(text):
            return
        start = max(start + 1, end - overlap)


def similarity(a, b):
    norm = math.sqrt(sum(x * x for x in a) * sum(y * y for y in b))
    return sum(x * y for x, y in zip(a, b, strict=True)) / norm if norm else 0


def split(strategy, key, text, parts, vectors):
    if strategy == "structured":
        for p in parts:
            yield p.text, p.text
    elif strategy == "parent":
        for parent in window(text, 1100, 100, True):
            for child in window(parent, 260, 26, True):
                yield child, parent
    elif strategy == "semantic":
        # Compare adjacent paragraph vectors only within one section of a single document.
        last = None
        buf = ""
        for p in parts:
            vector = vectors[key + ":" + p.chunkId]
            if last and (
                last.headingPath != p.headingPath
                or len(buf) + len(p.text) >= 500
                or similarity(vectors[key + ":" + last.chunkId], vector) < 0.62
            ):
                yield buf, buf
                buf = ""
            buf = (buf + "\n" + p.text).strip()
            last = p
        if buf:
            yield buf, buf
    else:
        for item in window(text, 500, 50, strategy == "recursive"):
            yield item, item


def evaluate(strategy, docs, vectors):
    start = time.monotonic()
    name = "exp-" + strategy + "-" + uuid.uuid4().hex[:12]
    es(
        name,
        "PUT",
        {
            "settings": {"number_of_replicas": 0},
            "mappings": {
                "properties": {
                    "doc": {"type": "keyword"},
                    "text": {"type": "text"},
                    "parent": {"type": "text", "index": False},
                }
            },
        },
    )
    # This random scratch index belongs exclusively to this invocation.
    try:
        entries = []
        for key, (_, _, text, parts) in docs.items():
            for index, parent in split(strategy, key, text, parts, vectors):
                entries.append(json.dumps({"index": {"_id": str(len(entries) // 2)}}))
                entries.append(
                    json.dumps({"doc": key, "text": index, "parent": parent}, ensure_ascii=False)
                )
        res = es(name + "/_bulk?refresh=true&filter_path=errors", "POST", "\n".join(entries) + "\n")
        if res["errors"]:
            raise RuntimeError("bulk indexing failed")
        elapsed = round(time.monotonic() - start, 2)
        rows = []
        for c in cases([]):
            eligible = [k for k, (_, m, _, _) in docs.items() if allowed(m, c)]
            gold = c.get("evidence", {})
            q = {
                "size": 5,
                "query": {
                    "bool": {
                        "filter": [{"terms": {"doc": eligible}}],
                        "must": [{"match": {"text": c["question"]}}],
                    }
                },
                "sort": ["_score", {"doc": "asc"}],
            }
            results = es(name + "/_search", "POST", q)["hits"]["hits"]
            matched = {}
            for i, result in enumerate(results, 1):
                item = result["_source"]
                k = item["doc"]
                if k not in eligible:
                    raise ValueError("scope violation")
                if k in gold and gold[k] in item["parent"]:
                    matched.setdefault(k, i)
            rows.append(
                {"id": c["id"], "docs": [x["_source"]["doc"] for x in results], "match": matched}
            )
        rr = [
            1 / min(r["match"].values()) if r["match"] else 0
            for r in rows
            if not r["id"].startswith("N")
        ]
        return {
            "strategy": strategy,
            "chunks": len(entries) // 2,
            "seconds": elapsed,
            "hit5": round(sum(v > 0 for v in rr) / len(rr), 4),
            "mrr5": round(sum(rr) / len(rr), 4),
            "cases": rows,
        }
    finally:
        es(name, "DELETE")


def main():
    data = es(
        "v1/_search",
        "POST",
        {"size": 5000, "_source": ["chunkId", "vector"], "query": {"term": {"withdrawn": False}}},
    )["hits"]["hits"]
    vectors = {
        r["_source"]["chunkId"]: r["_source"]["vector"] for r in data if "vector" in r["_source"]
    }
    docs = {}
    for key, (path, meta) in collect().items():
        text = course_text(path.read_text("utf-8-sig"))
        parts = chunk_blocks(key, parse(path.name, text, course=meta["knowledgeSpace"] == "course"))
        text = re.sub(r"(?s)^---\n.*?\n---\n", "", text, count=1)
        docs[key] = (path, meta, text, parts)
    results = []
    for s in ("fixed", "recursive", "parent", "semantic", "structured"):
        result = evaluate(s, docs, vectors)
        print({k: v for k, v in result.items() if k != "cases"}, flush=True)
        results.append(result)
    (LAB / "reports").mkdir(exist_ok=True)
    (LAB / "reports" / "splits.json").write_text(
        json.dumps(results, ensure_ascii=False, indent=1) + "\n", "utf8"
    )


if __name__ == "__main__":
    main()
