"""Paired replay. Each HTTP request contains the question and scope, never a target."""

import argparse
import re
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone

from lab import archive, call, emit, stamp
from scenario import GRANTS, PREFIX, SCANS, TASKS


def in_scope(task, chunk):
    if chunk.startswith(task.prefix):
        return True
    return (
        task.prefix == PREFIX
        and "staff" in GRANTS[task.actor]
        and chunk.startswith("meeting-exp-")
    )


def includes(text, word):
    if word.isdecimal():
        return bool(re.search(r"(?<![\d.])" + word + r"(?![\d.])", text))
    return word in text


def score(task, result):
    citations = result.get("citations", [])
    docs = {
        item["chunkId"].split(":")[0]
        for item in citations
        if item["documentVersion"] == 1
    }
    if any(not in_scope(task, c["chunkId"]) for c in citations):
        raise ValueError("Unexpected document scope")
    answer = result.get("answer") or ""
    missing = [w for w in task.terms if not includes(answer, w)]
    absent = sorted(set(task.refs) - docs)
    refused = result.get("refusalReason")
    anchored = all(
        any(
            c["chunkId"].startswith(d + ":") and "@ocr-" in c["sourceAnchor"]
            for c in citations
        )
        for d in task.refs
        if d in {task.prefix + k for k in SCANS}
    )
    if task.refs:
        ok = bool(answer) and not refused and not missing and not absent and anchored
    else:
        ok = refused == "NO_EVIDENCE" and not answer and not citations
    return {
        "correct": ok,
        "termsMissing": missing,
        "refsMissing": absent,
        "docs": sorted(docs),
        "anchors": [c["sourceAnchor"] for c in citations],
        "answer": answer,
        "reason": refused,
    }


def query(pair):
    task, variant = pair
    backend = "GRAPH_GLOBAL" if variant == "GRAPH" and task.id == "G06" else variant
    if backend == "GRAPH":
        backend = "GRAPH_LOCAL"
    status, result, ms = call("answers", task.request(), task.actor, backend=backend)
    return dict(
        id=task.id,
        actor=task.actor,
        variant=variant,
        status=status,
        ms=ms,
        trace=result.get("traceId"),
        cached=result.get("cached"),
        degraded=result.get("degraded"),
        **score(task, result),
    )


def replay(name, tasks, variants, worker=query, workers=2, reverse=False):
    snapshot = stamp()
    pairs = [
        (task, variant)
        for i, task in enumerate(tasks)
        for variant in (variants[::-1] if (i % 2 == 1) != reverse else variants)
    ]
    with archive(name) as f:
        emit(
            f,
            started=datetime.now(timezone.utc).isoformat(),
            snapshot=snapshot,
            planned=len(pairs),
        )
        # At most one request per question is in flight; variants have separate execution blocks.
        with ThreadPoolExecutor(max_workers=workers) as pool:
            for offset in range(len(variants)):
                for row in pool.map(worker, pairs[offset :: len(variants)]):
                    emit(f, **row)
        end = stamp()
        emit(f, finished=datetime.now(timezone.utc).isoformat(), snapshot=end)
        if snapshot != end:
            raise RuntimeError("Snapshot changed; keep this run for diagnosis only")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("name")
    opts = parser.parse_args()
    replay(opts.name, TASKS, ["ELASTICSEARCH", "GRAPH"])
