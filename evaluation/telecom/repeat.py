"""Separate F04 diagnostic after repair. Never merge these calls into the frozen 30."""

import json

from lab import archive, emit, stamp
from live import INPUT, ask, isolated, snapshot

if __name__ == "__main__":
    task = next(
        t for t in json.loads(INPUT.read_text("utf8"))["cases"] if t["id"] == "F04"
    )
    with archive("telecom27-f04") as stream:
        emit(
            stream,
            jar=isolated(),
            isolated=snapshot(),
            main=stamp(),
            request=task["request"],
        )
        for attempt in range(1, 6):
            row = ask(task, "formal")
            emit(stream, attempt=attempt, **row)
            print(attempt, row["reason"], row["cached"], flush=True)
        emit(stream, isolated=snapshot(), main=stamp())
