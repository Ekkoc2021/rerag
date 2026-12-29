"""Synthetic read and conversation samples against an existing lab. No document writes."""

import hashlib
import json
from pathlib import Path
from uuid import uuid4

from lab import archive, binary, call, emit, need, stamp

FILE = Path("frozen.json")
PACK = json.loads(FILE.read_text("utf8"))
TASKS = {t["id"]: t for t in PACK["cases"]}


def chunks(items):
    return [r["chunkId"] for r in items]


def trace_queries(out):
    for key in ("B01", "B02", "B04", "B05", "B06", "B07", "N01", "N02", "N07", "H19"):
        t = TASKS[key]
        user = t["actor"]
        request = t["request"]
        code, data, ms = call("lab/rank", request, user)
        rankings = data.get("rankings", {})
        emit(
            out,
            kind="rank",
            id=key,
            status=code,
            ms=ms,
            actor=user,
            trace=data.get("runId"),
            vector=rankings.get("vectorAvailable"),
            rerank=rankings.get("rerankStatus"),
            **{
                k: chunks(rankings.get(k, []))
                for k in ("lexical", "dense", "fused", "ranked")
            },
        )
        code, r, ms = call("answers", request, user, backend="ELASTICSEARCH")
        emit(out, kind="answer", id=key, actor=user, status=code, ms=ms, **response(r))
    for key in ("B06", "H19", "N07"):
        t = TASKS[key]
        code, r, ms = call("lab/diagnose", t["request"], t["actor"])
        emit(
            out, kind="diagnose", id=key, status=code, ms=ms, detail=r.get("diagnostic")
        )
    t = TASKS["H19"]
    for strategy in (
        "NAIVE",
        "RERAG",
        "ADVANCED",
        "CRAG",
        "ADAPTIVE",
        "SELF_RAG",
        "AGENTIC",
    ):
        code, r, ms = call(
            f"lab/experiment?strategy={strategy}&generate=false",
            t["request"],
            t["actor"],
        )
        emit(
            out,
            kind="strategy",
            id="H19",
            strategy=strategy,
            status=code,
            ms=ms,
            hits=chunks(r.get("hits", [])),
            actions=[d["action"] for d in r.get("decisions", [])],
        )


def response(r):
    return {
        "trace": r.get("traceId"),
        "cached": r.get("cached"),
        "degraded": r.get("degraded"),
        "answer": r.get("answer"),
        "reason": r.get("refusalReason"),
        "citations": [
            {
                k: c.get(k)
                for k in ("chunkId", "sourceAnchor", "documentVersion", "text")
            }
            for c in r.get("citations", [])
        ],
    }


def conversation(out):
    uid = need("conversations", {"title": "专题28 · 合成渠道回放"}, "operator")[
        "conversationId"
    ]
    t = TASKS["B01"]
    first = {**t["request"], "conversationId": uid, "requestId": str(uuid4())}
    follow = {
        "question": "那森林套餐每月有多少国内流量？",
        "conversationId": uid,
        "requestId": str(uuid4()),
        "asOf": first["asOf"],
    }
    for label, req, actor in [
        ("ask", first, "operator"),
        ("replay", first, "operator"),
        ("changed", {**first, "question": "青芽现在何时生效？"}, "operator"),
        ("next", follow, "operator"),
        ("foreign", follow, "shop"),
    ]:
        code, r, ms = call("answers", req, actor)
        emit(
            out,
            kind="conversation",
            id=label,
            actor=actor,
            status=code,
            ms=ms,
            **response(r),
        )


def previews(out):
    for name in ("sheet44.png", "sheet62.png"):
        code, data, ms = call("graph/preview", binary(name))
        emit(
            out,
            kind="preview",
            id=name,
            status=code,
            ms=ms,
            sha=hashlib.sha256(Path(name).read_bytes()).hexdigest(),
            parts=[{k: p.get(k) for k in ("text", "sourceAnchor")} for p in data],
        )


if __name__ == "__main__":
    for user, spaces in PACK["grants"].items():
        if sorted(need("iam/me", actor=user)["access"]["spaces"]) != sorted(spaces):
            raise ValueError(user)
    with archive("source28-primary") as out:
        emit(out, snapshot=stamp(), tasks=hashlib.sha256(FILE.read_bytes()).hexdigest())
        trace_queries(out)
        conversation(out)
        previews(out)
        emit(out, snapshot=stamp())
