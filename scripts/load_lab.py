"""Small bounded lab throughput probe. Separate Redis replay and live hybrid rank calls."""

import argparse
import json
import math
import statistics
import time
from concurrent.futures import ThreadPoolExecutor

from lab import LAB, Failure, api, cases, query


def measure(mode, user, body):
    start = time.monotonic()
    try:
        reply = api(mode, user, body)
        ok = (
            reply["cached"] and reply["outcome"] == "ANSWER_READY"
            if mode == "/answers"
            else reply["rankings"]["vectorAvailable"]
            and reply["rankings"]["rerankStatus"] == "OK"
            and bool(reply["rankings"]["ranked"])
        )
    except Failure:
        ok = False
    return bool(ok), round((time.monotonic() - start) * 1000)


def run():
    rows = []
    samples = [query(case) for case in cases(["B01", "B04"])]
    for user, body in samples:
        api("/answers", user, body)
        if not api("/answers", user, body)["cached"]:
            raise RuntimeError("cannot warm test data")
    for mode in ("/answers", "/lab/rank"):
        for concurrency in (1, 2, 4):
            count = 12
            start = time.monotonic()
            with ThreadPoolExecutor(concurrency) as pool:
                batch = list(
                    pool.map(
                        lambda n, current=mode: measure(current, *samples[n % len(samples)]),
                        range(count),
                    )
                )
            elapsed = time.monotonic() - start
            times = sorted(t for _, t in batch)
            successes = sum(ok for ok, _ in batch)
            row = {
                "mode": "warm" if mode == "/answers" else "rank",
                "concurrency": concurrency,
                "n": count,
                "errors": count - successes,
                "p50ms": statistics.median(times),
                "p95ms": times[math.ceil(0.95 * count) - 1],
                "successPerSecond": round(successes / elapsed, 2),
            }
            print(row, flush=True)
            rows.append(row)
            if not successes:
                raise RuntimeError("probe stopped")
    return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--name", required=True)
    args = parser.parse_args()
    if not args.name.replace("-", "").isalnum():
        parser.error("invalid name")
    result = run()
    with (LAB / "reports" / (args.name + ".json")).open("x", encoding="utf8") as fp:
        json.dump(result, fp, indent=2)
        fp.write("\n")
    raise SystemExit(int(any(row["errors"] for row in result)))
