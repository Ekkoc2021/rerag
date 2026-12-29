"""Collect only the scoped pilot policy. No order details leave the fixture database."""

from lab import archive, call, emit, stamp

if __name__ == "__main__":
    import json
    from pathlib import Path

    tasks = json.loads(Path("frozen.json").read_text())["cases"]
    start = stamp()
    with archive("policy32") as f:
        for t in tasks:
            if t["id"] not in ("B01", "F01"):
                continue
            status, r, ms = call(
                "answers", t["request"], t["actor"], backend="ELASTICSEARCH"
            )
            if status != 200 or start != stamp():
                raise RuntimeError("No stable response")
            emit(
                f,
                id=t["id"],
                snapshot=start,
                actor=t["actor"],
                request=t["request"],
                ms=ms,
                trace=r["traceId"],
                answer=r.get("answer"),
                reason=r.get("refusalReason"),
                citations=[
                    {k: c[k] for k in ("chunkId", "text", "documentVersion")}
                    for c in r.get("citations", [])
                ],
            )
