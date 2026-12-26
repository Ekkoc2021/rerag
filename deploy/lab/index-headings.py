"""Add a full-text subfield without changing source documents, vector values or business versions."""

import json
from pathlib import Path
from urllib.request import ProxyHandler, Request, build_opener

INDEX = "http://127.0.0.1:19201/rerag-demo-evidence-v1"
CLIENT = build_opener(ProxyHandler({}))
MISSING = {
    "bool": {
        "filter": [{"term": {"knowledgeSpace": "course"}}, {"exists": {"field": "sourceAnchor"}}],
        "must_not": [{"exists": {"field": "sourceAnchor.heading"}}],
    }
}


def call(path, method="GET", data=None):
    key = Path("/etc/rerag/demo/lab.es.key").read_text().strip()
    req = Request(
        INDEX + path,
        json.dumps(data).encode() if data else None,
        headers={"Authorization": "ApiKey " + key, "Content-Type": "application/json"},
        method=method,
    )
    with CLIENT.open(req, timeout=180) as reply:
        return json.load(reply)


def main():
    total = call("/_count")["count"]
    if not 0 < total <= 5000:
        raise RuntimeError("verify sizing first")
    field = call("/_mapping")["rerag-demo-evidence-v1"]["mappings"]["properties"]["sourceAnchor"]
    if field["type"] != "keyword":
        raise RuntimeError("unexpected source mapping")
    updated = call(
        "/_mapping",
        "PUT",
        {
            "properties": {
                "sourceAnchor": {"type": "keyword", "fields": {"heading": {"type": "text"}}}
            }
        },
    )
    if not updated["acknowledged"]:
        raise RuntimeError("mapping not ready")
    pending = call("/_count", "POST", {"query": MISSING})["count"]
    if pending:
        result = call(
            "/_update_by_query?refresh=true&requests_per_second=250&scroll_size=200",
            "POST",
            {"query": MISSING},
        )
        if result["failures"] or result["version_conflicts"] or result["updated"] != pending:
            raise RuntimeError("incomplete backfill, verify writers")
    if call("/_count")["count"] != total or call("/_count", "POST", {"query": MISSING})["count"]:
        raise RuntimeError("count mismatch")
    print("heading backfill", pending, "source records", total)


if __name__ == "__main__":
    main()
