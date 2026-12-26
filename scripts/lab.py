"""ReRAG lab client. Use the loopback SSH forward only. No credentials in reports."""

import argparse
import hashlib
import json
import os
import re
import sys
import time
from urllib import error, request

from check_knowledge import DEFAULT_DATE, LAB, collect

USERS = {
    "course": "learner",
    "care": "care",
    "retail": "shop",
    "review": "reviewer",
    "staff": "staff",
    "retail,care": "operator",
    "retail,care,staff": "supervisor",
}
BASE = "http://127.0.0.1:18080/api/v1"
OPENER = request.build_opener(request.ProxyHandler({}))


class Failure(Exception):
    pass


def api(path, user, payload=None, method=None, timeout=140, *, options=None, info=None):
    headers = {"Content-Type": "application/json", "X-User-Id": user}
    for k, v in (options or {}).items():
        if k not in {"Strategy", "Expansion", "Backend"}:
            raise ValueError("unknown retrieval option")
        headers["X-Rerag-" + k] = v
    secret = os.getenv("RERAG_TOKEN_" + user.upper())
    if secret:
        headers["Authorization"] = "Bearer " + secret
    data = json.dumps(payload, ensure_ascii=False).encode() if payload is not None else None
    req = request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with OPENER.open(req, timeout=timeout) as response:
            if info is not None:
                info["steps"] = response.headers.get("X-Rerag-Steps", "").split(",")
            return json.loads(response.read() or b"{}")
    except error.HTTPError as e:
        try:
            code = json.loads(e.read()).get("code", "")
        except ValueError:
            code = ""
        raise Failure(str(e.code) + " " + str(code)[:50]) from None
    except (OSError, ValueError) as e:
        raise Failure(type(e).__name__) from None


def course_text(text):
    # Keep source line numbers. Remove exported private links before sending to the lab.
    text = re.sub(r"https?://[\w.-]*feishu\.cn/[^\s)>\]]+", "[source]", text)
    if re.search(r"sk-[a-zA-Z0-9_-]{18,}|-----BEGIN .*PRIVATE KEY-----", text):
        raise Failure("review possible secret before importing")
    return text


def ingest(ids):
    manifest = LAB / "published.json"
    log = json.loads(manifest.read_text("utf8")) if manifest.exists() else {}
    problems = []
    for key, (file, meta) in sorted(collect().items(), key=lambda pair: pair[0].startswith("ch")):
        if ids and key not in ids:
            continue
        try:
            doc = dict(
                meta,
                documentId=key,
                filename=file.name,
                version=meta.get("version", 1),
                trustLevel="OFFICIAL",
                content=course_text(file.read_text("utf-8-sig")),
            )
            digest = hashlib.sha256(json.dumps(doc, sort_keys=True).encode()).hexdigest()
            try:
                old = api("/documents/" + key, "curator")
            except Failure as e:
                if not str(e).startswith("404"):
                    raise
                old = None
            if old:
                if (
                    log.get(key, {}).get("hash") == digest
                    and old["version"] == log[key]["version"]
                    and old["knowledgeSpace"] == doc["knowledgeSpace"]
                ):
                    print(key, "unchanged", flush=True)
                    continue
                raise Failure("existing publication differs; review before changing version")
            result = api(
                "/knowledge-bases/" + doc["knowledgeSpace"] + "/documents",
                "curator",
                doc,
                timeout=480,
            )
            log[key] = dict(result, hash=digest)
            temp = manifest.with_suffix(".tmp")
            temp.write_text(json.dumps(log, indent=2, sort_keys=True) + "\n", "utf8")
            temp.replace(manifest)
            print(key, result.get("chunkCount"), flush=True)
        except Failure as e:
            problems.append(key)
            print(key, e, flush=True)
    return bool(problems)


def cases(ids):
    data = [json.loads(l) for l in (LAB / "cases.jsonl").read_text("utf8").splitlines()]
    unknown = set(ids) - {c["id"] for c in data}
    if unknown:
        raise Failure("unknown case id")
    return [c for c in data if not ids or c["id"] in ids]


def query(c):
    return USERS[",".join(c.get("grantedSpaces", ["course"]))], {
        "question": c["question"],
        "asOf": c.get("asOf", DEFAULT_DATE),
        "dimensions": c.get("dimensions", {}),
    }


def answers(ids):
    failed = False
    for c in cases(ids):
        user, q = query(c)
        start = time.monotonic()
        try:
            out = api("/answers", user, q)
            citations = [i["chunkId"].split(":")[0] for i in out["citations"]]
            print(
                c["id"],
                out["outcome"],
                out["refusalReason"],
                citations,
                str(out["answer"])[:125],
                round(time.monotonic() - start, 1),
                flush=True,
            )
            if c.get("refuse"):
                failed |= out["refusalReason"] != c["refuse"]
            else:
                failed |= not set(c["evidence"]).issubset(citations)
        except Failure as e:
            print(c["id"], e, flush=True)
            failed = True
    return failed


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=["index", "query", "status"])
    p.add_argument("ids", nargs="*")
    args = p.parse_args()
    if args.action == "index":
        return ingest(args.ids)
    if args.action == "status":
        for k in collect():
            print(k, api("/documents/" + k, "curator")["version"])
        return False
    return answers(args.ids or ["B01", "N01", "N02"])


if __name__ == "__main__":
    sys.exit(int(main()))
