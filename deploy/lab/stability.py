"""Bounded lab-only closed-loop trials. Keep stdout as JSONL. --summarize is entirely offline."""
import argparse
import json
import math
import re
import ssl
import sys
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from pathlib import Path
from threading import Barrier
from urllib.error import HTTPError, URLError
from urllib.request import HTTPSHandler, ProxyHandler, Request, build_opener

PRIVATE = Path("/etc/rerag/demo")
EDGE = "https://127.0.0.1:18443"
CANARY = "http://127.0.0.1:18089"
AGENT = "course-guide@1"
TIMEOUT = 75
# Previously published development questions only. Check source AND discriminating terms.
RETAIL = [
    ("B01", "北区营业厅办青芽，每月含税多少钱？", "branch", ("30", "gel")),
    ("B02", "在客户端申请青芽的线上专享月费是多少？", "online", ("10", "gel")),
    ("B03", "北区营业厅森林套餐每月国内流量是多少？", "branch", ("45", "gb")),
    ("B06", "线上青芽能否开纸质账单？", "online", ("电子",)),
]
COURSE = [
    ("K02", "课程为 Stage 2 的忠实度和命中率分别设了什么目标？", "ch00", ("0.85", "0.8")),
    ("K03", "项目概述中，第三阶段靠哪种策略按问题复杂度选路？", "ch01", ("adaptive",)),
    ("K06", "检索结果里正确来源排得越靠前，哪项排名指标越高？", "ch02", ("mrr",)),
    ("K08", "架构篇的基础分块长度和重叠量是多少？", "ch03", ("500", "50")),
]


def emit(row):
    print(json.dumps(row, ensure_ascii=False, separators=(",", ":")), flush=True)


def summarize(group, samples):
    if sorted(r["i"] for r in samples) != list(range(group["n"])):
        raise ValueError("Incomplete group: " + group["mode"])
    times = sorted(r["ms"] for r in samples)
    wall = max(r["startMs"] + r["ms"] for r in samples) / 1000
    good = sum(r["ok"] for r in samples)
    return {
        **group,
        "wallSec": round(wall, 4),
        "requestsPerSec": round(len(samples) / wall, 3),
        "goodPerSec": round(good / wall, 3),
        "p50": times[math.ceil(len(times) * 0.50) - 1],
        "p95": times[math.ceil(len(times) * 0.95) - 1],
        "p99": times[math.ceil(len(times) * 0.99) - 1],
        "max": times[-1],
        "ok": good,
        "cached": sum(r.get("cached") is True for r in samples),
        "degraded": sum(r.get("degraded") is True for r in samples),
        "status": dict(Counter(str(r["http"]) for r in samples)),
        "failures": dict(Counter(r["failure"] for r in samples if not r["ok"])),
    }


def report(lines):
    group = None
    rows = []
    for line in lines:
        row = json.loads(line)
        if "mode" in row:
            if group:
                emit(summarize(group, rows))
            group, rows = row, []
        elif group:
            rows.append(row)
        else:
            raise ValueError("Missing header")
    if not group:
        raise ValueError("No measurements")
    emit(summarize(group, rows))


class Lab:
    def __init__(self, isolated, profile="retail"):
        self.profile = profile
        self.cases = RETAIL if profile == "retail" else COURSE
        actor = "shop" if profile == "retail" else "learner"
        self.url = (CANARY if isolated else EDGE) + "/api/v1/answers"
        self.client = build_opener(ProxyHandler({}), HTTPSHandler(
            context=ssl.create_default_context(cafile=str(PRIVATE / "edge.crt"))))
        users = (PRIVATE / "lab.users").read_text().splitlines()
        token = dict(line.split("=", 1) for line in users if "=" in line)[actor]
        self.headers = {"Content-Type": "application/json", "X-User-Id": actor,
                        "Authorization": "Bearer " + token, "X-Rerag-Agent": AGENT}
        self.base = datetime.now(timezone.utc).replace(year=2026, month=6, day=8)
        self.offset = 0

    def sample(self, i, mode, origin):
        case, question, doc, terms = self.cases[i % len(self.cases)]
        channel = "app" if doc == "online" else "shop"
        dimensions = {} if self.profile == "course" else {"region": "north", "channel": channel}
        # Exact instants are part of the answer key, all within one validity window.
        stamp = self.base + timedelta(microseconds=self.offset + i if mode == "fresh" else 0)
        payload = json.dumps({"question": question, "asOf": stamp.isoformat(), "dimensions": dimensions}).encode()
        request = Request(self.url, payload, headers=self.headers)
        start = time.perf_counter()
        row = {"i": i, "case": case, "asOf": stamp.isoformat(), "http": 0,
               "startMs": round((start - origin) * 1000, 3), "ok": False}
        try:
            with self.client.open(request, timeout=TIMEOUT) as response:
                data = json.load(response)
                row["http"] = response.status
                row["steps"] = response.headers.get("X-Rerag-Steps", "")
            docs = sorted({c["chunkId"].split(":")[0] for c in data["citations"]})
            answer = (data.get("answer") or "").lower()
            # Accept trailing zeros, never count 50 inside 500.
            found = all(re.search(r"(?<![\d.])" + re.escape(t) + r"0*(?![\d.])", answer)
                        if "." in t else re.search(r"(?<!\d)" + re.escape(t) + r"(?!\d)", answer)
                        for t in terms)
            row.update(trace=data["traceId"], outcome=data["outcome"], cached=data["cached"],
                       degraded=data["degraded"], reason=data.get("degradationReason"),
                       rounds=data["rounds"], docs=docs, termMatch=found)
            failure = None
            if data["outcome"] != "ANSWER_READY":
                failure = data.get("refusalReason") or "NO_ANSWER"
            elif mode != "warmup" and data["cached"] != (mode == "cached"):
                failure = "CACHE_MISMATCH"
            elif data["degraded"] != (mode == "fallback") or (
                    mode == "fallback" and row["reason"] != "model_fallback"):
                failure = "ROUTE_MISMATCH"
            elif doc not in docs or not found:
                failure = "SOURCE_OR_TERM"
            if failure:
                row["failure"] = failure
            else:
                row["ok"] = True
        except HTTPError as error:
            row.update(http=error.code, failure="HTTP_" + str(error.code))
            error.close()
        except (TimeoutError, URLError, OSError, ValueError, KeyError, TypeError) as error:
            row["failure"] = type(error).__name__
        row["ms"] = round((time.perf_counter() - start) * 1000, 3)
        return row

    def measure(self, mode, width, n):
        group = {"mode": mode, "concurrency": width, "n": n, "startUtc": datetime.now(timezone.utc).isoformat(),
                     "agent": AGENT, "timeoutSec": TIMEOUT, "profile": self.profile,
                     "path": "gateway-tls" if self.url.startswith("https") else "canary"}
        emit(group)
        self.offset += n + 1
        ready = Barrier(width + 1)

        def lane(index):
            ready.wait()
            return [self.sample(i, mode, origin) for i in range(index, n, width)]

        with ThreadPoolExecutor(max_workers=width) as pool:
            futures = [pool.submit(lane, i) for i in range(width)]
            origin = time.perf_counter()
            ready.wait()
            rows = sorted((row for f in futures for row in f.result()), key=lambda r: r["i"])
        for row in rows:
            emit(row)
        return summarize(group, rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    options = parser.add_mutually_exclusive_group(required=True)
    parser.add_argument("--profile", choices=["retail","course","mismatch"], default="retail")
    options.add_argument("--summarize", type=Path)
    options.add_argument("--mode", choices=["cached", "fresh", "probe", "burst"])
    args = parser.parse_args()
    if args.summarize:
        with args.summarize.open(encoding="utf-8-sig") as lines:
            report(lines)
        return
    lab = Lab(False, args.profile)
    if args.mode in ("probe", "burst"):
        # A single bounded batch above the two replicas' 6+6 ingress permits. No retries.
        width, n = (16, 16) if args.mode == "burst" else (1, 4)
        lab.measure("fresh", width, n)
        return
    if args.mode == "cached" and lab.measure("warmup", 1, 4)["ok"] != 4:
        sys.exit("Warm-up failed, inspect samples")
    for width in (1, 2, 4, 8):
        result = lab.measure(args.mode, width, 24 if args.mode == "fresh" else 32)
        if result["ok"] < 0.75 * result["n"] or result["status"].get("429"):
            sys.exit("Safety stop, inspect samples before increasing load")


if __name__ == "__main__":
    main()
