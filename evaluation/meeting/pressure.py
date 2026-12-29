"""Bounded open-loop load on the lab VM. Don't queue late jobs or retry throttles."""

import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path

from lab import archive, binary, call, emit, stamp
from measure import query
from scenario import TASKS
from seed import publish, sync
from trials import trial


def metrics():
    mem = {
        k: int(v.strip().split()[0]) // 1024
        for k, v in (
            row.split(":", 1) for row in Path("/proc/meminfo").read_text().splitlines()
        )
        if k in ("MemAvailable", "SwapFree")
    }
    mem["load1"] = float(Path("/proc/loadavg").read_text().split()[0])
    mem["utc"] = datetime.now(timezone.utc).isoformat()
    return mem


def publish_ocr():
    begin = time.perf_counter()
    doc = "meet24proof-scan"
    if call("documents/" + doc)[0] != 404:
        raise ValueError("Only a new OCR namespace is allowed")
    receipt = publish(
        doc, "staff", "scan", binary("scan44.png"), region="meeting24proof"
    )
    return {"write": receipt, "ms": round(1000 * (time.perf_counter() - begin))}


def pressure(
    name, count, interval, ids, concurrent_ocr=False, *, worker=None, prefix="s24-"
):
    tasks = {task.id: task for task in TASKS}

    def send(slot):
        t = tasks[ids[slot % len(ids)]]
        start = time.monotonic()
        row = (
            worker(t, slot)
            if worker
            else trial((t, "D" if t.id.startswith("G") else "ROUTED"))
        )
        return {"slot": slot, "arrivedMs": round((start - origin) * 1000), **row}

    with archive(prefix + name) as f, ThreadPoolExecutor(max_workers=4) as pool:
        emit(
            f,
            snapshot=stamp(),
            planned=count,
            interval=interval,
            maxActive=3,
            ids=ids,
            metrics=metrics(),
        )
        origin = time.monotonic()
        active = set()
        rows = []
        write = None
        stopped = False

        def drain():
            for done in list(active):
                if done.done():
                    active.remove(done)
                    r = done.result()
                    rows.append(r)
                    emit(f, **r)

        for slot in range(count):
            seconds = origin + slot * interval - time.monotonic()
            if seconds > 0:
                time.sleep(seconds)
            drain()
            if slot % 10 == 0:
                m = metrics()
                emit(f, metrics=m)
                stopped = stopped or m["MemAvailable"] < 420
            if len(rows) >= 4 and all(r["status"] in (0, 429, 503) for r in rows[-4:]):
                stopped = True
            if stopped or len(active) >= 3 or seconds < -interval:
                emit(
                    f,
                    slot=slot,
                    skipped="stop"
                    if stopped
                    else "busy"
                    if len(active) >= 3
                    else "late",
                )
                continue
            active.add(pool.submit(send, slot))
            if concurrent_ocr and slot == 8:
                write = pool.submit(publish_ocr)
        while active:
            drain()
            time.sleep(0.05)
        if write:
            emit(f, **write.result())
        emit(
            f,
            metrics=metrics(),
            sent=len(rows),
            passed=sum(r["correct"] for r in rows),
            statuses=Counter(str(r["status"]) for r in rows),
            snapshot=stamp(),
            wall=round(time.monotonic() - origin, 2),
        )


def cache_check():
    with archive("s24-cache") as f:
        for n in range(2):
            for task in (TASKS[0], TASKS[12], TASKS[18]):
                emit(f, iteration=n, **query((task, "GRAPH")))


if __name__ == "__main__":
    pressure("simple", 18, 1.5, ["S01", "S02", "S03", "S04", "S06"])
    pressure("hops", 54, 0.5, ["G01", "G02", "G03", "G04", "G05", "G06"])
    pressure(
        "steady",
        144,
        1.25,
        ["S01", "C05", "G01", "O01", "N01", "G02", "C02", "S03"],
        True,
    )
    with archive("s24-vectors") as f:
        emit(f, **sync())
    cache_check()
