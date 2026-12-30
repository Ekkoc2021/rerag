"""Offline audit of a soak.py stream, including omitted slots and partial monitoring."""
import argparse
import itertools
import json
import math
from collections import Counter
from datetime import datetime
from pathlib import Path


def read_rows(path):
    return [json.loads(line) for line in path.read_text(encoding="utf-8-sig").splitlines()]


def distribution(rows):
    if not rows:
        return {"requests": 0}
    values = sorted(row["ms"] for row in rows)

    def percentile(p):
        return values[math.ceil(len(values) * p) - 1]

    return {
        "requests": len(rows),
        "ok": sum(r["ok"] for r in rows),
        "degraded": sum(r.get("degraded") is True for r in rows),
        "cached": sum(r.get("cached") is True for r in rows),
        "http": dict(Counter(str(r["http"]) for r in rows)),
        "failures": dict(Counter(r["failure"] for r in rows if not r["ok"])),
        "p50": percentile(.50), "p95": percentile(.95), "p99": percentile(.99), "max": values[-1],
    }


def resources(frames, start, end):
    readings = {}
    unavailable = 0
    for frame in frames:
        if "utc" in frame and not start <= datetime.fromisoformat(frame["utc"]) <= end:
            raise ValueError("Monitoring frame outside the run")
        for app in frame["apps"]:
            if "failure" in app:
                unavailable += 1
                continue
            readings.setdefault(str(app["port"]), []).append(app)
    apps = {}
    for port, samples in readings.items():
        app = {"samples": len(samples),
               "uptimeDrops": sum(a["uptime"] > b["uptime"] for a, b in itertools.pairwise(samples))}
        for key in ("uptime", "heapMiB", "cpu", "threads", "active"):
            values = [s[key] for s in samples]
            app[key] = {"first": values[0], "last": values[-1], "min": min(values), "max": max(values)}
        apps[port] = app
    return {"unavailable": unavailable, "apps": apps}


def summarize(stream, extra=()):
    headers = [r for r in stream if r.get("type") == "start"]
    if len(headers) != 1 or stream[-1].get("type") != "end":
        raise ValueError("Missing run header or end, check for an abort")
    header, footer = headers[0], stream[-1]
    period, width, count = header["periodSec"], header["concurrency"], header["batches"]
    elapsed = footer["elapsedSec"]
    if elapsed < count * period or count * period != header["minutes"] * 60:
        raise ValueError("Invalid measurement duration")
    rows = [r for r in stream if r.get("type") == "sample"]
    skipped = [r["batch"] for r in stream if r.get("type") == "skipped"]
    slots = [(r["batch"], r["lane"]) for r in rows]
    slots.extend((i, lane) for i in skipped for lane in range(width))
    if sorted(slots) != [(i, lane) for i in range(count) for lane in range(width)]:
        raise ValueError("Duplicated or missing slots")
    fresh = [r for r in rows if r["fresh"]]
    repeated = [r for r in rows if not r["fresh"]]
    if len({r["asOf"] for r in fresh}) != len(fresh):
        raise ValueError("Duplicate fresh instant")
    windows = []
    for start in range(0, count * period, 300):
        stop = min(start + 300, count * period)
        selected = [r for r in rows if start <= r["batch"] * period < stop]
        missed = width * sum(start <= i * period < stop for i in skipped)
        windows.append(dict(startSec=start, skipped=missed, **distribution(selected)))
    first = datetime.fromisoformat(header["startUtc"])
    last = datetime.fromisoformat(footer["endUtc"])
    frames = [r for r in stream if r.get("type") == "resources"]
    return {
        "plan": header, "finished": footer, "planned": width * count, "skipped": width * len(skipped),
        "requestsPerSec": round(len(rows) / elapsed, 4),
        "goodPerSec": round(sum(r["ok"] for r in rows) / elapsed, 4),
        "all": distribution(rows), "fresh": distribution(fresh), "repeated": distribution(repeated),
        "observedHits": distribution([r for r in rows if r.get("cached") is True]),
        "refills": distribution([r for r in repeated if r.get("cached") is False]),
        "byCase": {k: distribution([r for r in rows if r["case"] == k]) for k in sorted({r["case"] for r in rows})},
        "windows": windows, "resources": resources(frames + list(extra), first, last),
    }


def render(path, rows, summary):
    # Only include numeric observations and known case codes, no trace IDs or server strings.
    points = [[r["startMs"], r["ms"], r.get("cached") is True, r["fresh"], r["ok"], r["case"]]
              for r in rows if r.get("type") == "sample"]
    data = json.dumps({"points": points, "minutes": summary["plan"]["minutes"],
                           "skipped": summary["skipped"]}, separators=(",", ":"), allow_nan=False)
    template = Path(__file__).with_name("soak-view.html").read_text(encoding="utf-8")
    path.write_text(template.replace("/*DATA*/null", data.replace("<", "\\u003c")), encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("samples", type=Path)
    parser.add_argument("--resources", type=Path, help="Optional UTC monitoring stream")
    parser.add_argument("--html", type=Path, help="Write a standalone interactive chart")
    args = parser.parse_args()
    rows = read_rows(args.samples)
    result = summarize(rows, read_rows(args.resources) if args.resources else [])
    if args.html:
        render(args.html, rows, result)
    print(json.dumps(result, indent=2, allow_nan=False))
