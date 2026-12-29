"""Replay a three-edge asset lookup and a permission control in the existing demo."""

from lab import archive, call, emit, stamp
from scenario import TASKS

if __name__ == "__main__":
    task = next(t for t in TASKS if t.id == "G01")
    with archive("source28-paths") as out:
        emit(out, snapshot=stamp())
        for actor in ("staff", "operator"):
            for mode in ("D", "VERIFIED"):
                status, data, ms = call("meeting/trials/" + mode, task.request(), actor)
                r = data.get("response", {})
                emit(
                    out,
                    id="meeting20-G01",
                    actor=actor,
                    arm=mode,
                    status=status,
                    ms=ms,
                    calls=data.get("calls"),
                    tokens=data.get("tokens"),
                    reason=r.get("refusalReason"),
                    expected=all(t in (r.get("answer") or "") for t in task.terms),
                    answered=bool(r.get("answer")),
                    refs=[c["chunkId"].split(":")[0] for c in r.get("citations", [])],
                )
        emit(out, snapshot=stamp())
