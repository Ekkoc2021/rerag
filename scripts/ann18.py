"""Run a small isolated Milvus REST benchmark. Only synthetic data and owned collections."""
import argparse
import hashlib
import ipaddress
import json
import math
import random
import time
import uuid
from datetime import datetime, timezone
from urllib.request import ProxyHandler, Request, build_opener

COUNT = 4096
DIM = 32
TESTS = 24
K = 10
SEED = 1804
REPEATS = 3


def timestamp():
    return datetime.now(tz=timezone.utc).isoformat()  # noqa: UP017 - the lab host runs Python 3.10


def emit(**row):
    print(json.dumps(row, separators=(",", ":"), allow_nan=False), flush=True)


def unit(rng):
    raw = [rng.gauss(0, 1) for _ in range(DIM)]
    length = math.sqrt(sum(x*x for x in raw))
    return [x / length for x in raw]


def samples():
    rng = random.Random(SEED)
    points = [unit(rng) for _ in range(COUNT)]
    queries = [unit(rng) for _ in range(TESTS)]
    # All vectors have unit length, so cosine ordering equals dot-product ordering.
    gold = []
    for q in queries:
        scores = [sum(a*b for a, b in zip(q, p, strict=True)) for p in points]
        gold.append(sorted(range(len(scores)), key=scores.__getitem__, reverse=True)[:K])
    return points, queries, gold


class Trial:
    def __init__(self, ip, consistency):
        self.url = f"http://{ip}:19530/v2/vectordb/"
        self.consistency = consistency
        self.client = build_opener(ProxyHandler({}))
        self.name = "teach18_" + uuid.uuid4().hex

    def call(self, op, **data):
        req = Request(self.url + op, json.dumps({"collectionName": self.name, **data}).encode(),
                      {"Content-Type": "application/json"})
        with self.client.open(req, timeout=30) as response:
            result = json.load(response)
        if result.get("code") != 0:
            raise RuntimeError(op, result.get("code"), str(result.get("message"))[:240])
        return result.get("data")

    def run(self, kind, options, widths, points, queries, gold):
        emit(mode="creating", name=self.name, kind=kind, options=options)
        schema = {"autoId": False, "enableDynamicField": False, "fields": [
            {"fieldName": "id", "dataType": "Int64", "isPrimary": True},
            {"fieldName": "vector", "dataType": "FloatVector", "elementTypeParams": {"dim": str(DIM)}}]}
        self.call("collections/create", schema=schema)
        try:
            self.build(kind, options, points)
            for width in widths:
                self.search(kind, width, queries[0], self.consistency)
            for repeat in range(REPEATS):
                for i, q in enumerate(queries):
                    offset = (i + repeat) % len(widths)
                    for width in widths[offset:] + widths[:offset]:
                        start = time.perf_counter()
                        found = self.search(kind, width, q, self.consistency)
                        ms = round((time.perf_counter() - start) * 1000, 3)
                        emit(mode="query", kind=kind, width=width, repeat=repeat, q=i, exact=gold[i],
                             found=found, hits=len(set(gold[i]) & set(found)), ms=ms)
            # Change only consistency for the same queries on this very same loaded collection.
            for i in (2, 6, 19):
                for level in ("Strong", "Bounded", "Bounded", "Strong"):
                    start = time.perf_counter()
                    found = self.search(kind, widths[0], queries[i], level)
                    emit(mode="pair", kind=kind, q=i, width=widths[0], consistency=level, found=found,
                         exact=gold[i], ms=round((time.perf_counter() - start) * 1000, 3))
        finally:
            self.call("collections/drop")
            if self.call("collections/has")["has"]:
                raise RuntimeError("Cleanup was not confirmed")
            emit(mode="removed", name=self.name)

    def build(self, kind, options, points):
        for offset in range(0, COUNT, 512):
            batch = [{"id": i, "vector": points[i]} for i in range(offset, offset + 512)]
            if self.call("entities/insert", data=batch)["insertCount"] != len(batch):
                raise RuntimeError("Incomplete insert")
        self.call("collections/flush")
        start = time.monotonic()
        self.call("indexes/create", indexParams=[{"fieldName": "vector", "indexName": "lesson",
                  "metricType": "COSINE", "indexType": kind, "params": options}])
        # Loading before the sealed segment is indexed can temporarily give exact-search results.
        load_sent = False
        last = None
        for _ in range(60):
            info = self.call("indexes/describe", indexName="lesson")[0]
            if not load_sent and int(info.get("indexedRows", 0)) == COUNT:
                emit(mode="before_load", kind=kind, detail=info)
                self.call("collections/load")
                load_sent = True
            state = self.call("collections/get_load_state")["loadState"] if load_sent else "NotRequested"
            if (info.get("indexedRows"), state) != last:
                emit(mode="index", kind=kind, detail=info, state=state)
                last = (info.get("indexedRows"), state)
            if (int(info.get("indexedRows", 0)) == COUNT and state == "LoadStateLoaded"
                    and info.get("indexType") == kind):
                emit(mode="ready", kind=kind, ms=round((time.monotonic() - start) * 1000, 3))
                return
            time.sleep(1)
        raise RuntimeError("Index incomplete, refusing to benchmark unindexed rows")

    def search(self, kind, width, q, consistency):
        param = "ef" if kind == "HNSW" else "nprobe"
        rows = self.call("entities/search", data=[q], annsField="vector", limit=K, consistencyLevel=consistency,
                         searchParams={"params": {param: width}})
        ids = [int(row["id"]) for row in rows]
        if len(set(ids)) != K or len(ids) != K or not all(0 <= x < COUNT for x in ids):
            raise RuntimeError("Invalid neighbors")
        return ids


def main(ip, consistency):
    if not ip.is_private:
        raise ValueError("Use the private Docker address of the lab vector service")
    points, queries, gold = samples()
    emit(mode="begin", utc=timestamp(), seed=SEED, size=COUNT,
         dimensions=DIM, queries=TESTS, k=K, repeats=REPEATS, consistency=consistency,
         digest=hashlib.sha256(json.dumps([points, queries]).encode()).hexdigest())
    Trial(ip, consistency).run("HNSW", {"M": 8, "efConstruction": 64}, [10, 32, 128], points, queries, gold)
    Trial(ip, consistency).run("IVF_FLAT", {"nlist": 64}, [1, 8, 64], points, queries, gold)
    emit(mode="end", utc=timestamp())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ip", type=ipaddress.IPv4Address)
    parser.add_argument("--consistency", choices=["Strong", "Bounded"], default="Bounded")
    args = parser.parse_args()
    main(args.ip, args.consistency)
