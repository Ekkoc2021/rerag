"""Only synthetic prompts. Run beside lab.py and frozen.json on the pilot host."""

import json
from pathlib import Path

from lab import archive, call, emit, stamp


def collect():
    tasks = json.loads(Path("frozen.json").read_text("utf8"))["cases"]
    with archive("replay29") as out:
        emit(out, snapshot=stamp())
        for t in tasks:
            if t["id"] not in (
                "B01",
                "B02",
                "B04",
                "B05",
                "B06",
                "N01",
                "N02",
                "N07",
                "H19",
            ):
                continue
            code, data, ms = call(
                "answers", t["request"], t["actor"], backend="ELASTICSEARCH"
            )
            emit(
                out,
                id=t["id"],
                actor=t["actor"],
                status=code,
                ms=ms,
                trace=data.get("traceId"),
                cached=data.get("cached"),
                degraded=data.get("degraded"),
                answer=data.get("answer"),
                reason=data.get("refusalReason"),
                citations=[
                    {
                        k: c[k]
                        for k in ("chunkId", "sourceAnchor", "documentVersion", "text")
                    }
                    for c in data.get("citations", [])
                ],
            )
        emit(out, snapshot=stamp())


if __name__ == "__main__":
    collect()
