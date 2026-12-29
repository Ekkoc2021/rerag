"""Synthetic filtered ANN trial. No connections to application storage."""

import json
import os
import time
from collections import OrderedDict

import numpy as np
import psycopg

N, D, TENANTS = 12000, 64, 8


def emit(**data):
    print(json.dumps(data), flush=True)


def norm(a):
    return a / np.linalg.norm(a, axis=-1, keepdims=True)


def vector(x):
    return "[" + ",".join(map(str, x.tolist())) + "]"


class Cache:
    """One-process generation fence. Model, tenant, acl and time scope belong in the key."""

    def __init__(self, limit):
        self.generation = 0
        self.limit = limit
        self.data = OrderedDict()

    def invalidate(self):
        self.generation += 1
        self.data.clear()

    def put(self, key, generation, value):
        if self.generation != generation:
            return False
        self.data[key] = value
        self.data.move_to_end(key)
        if len(self.data) > self.limit:
            self.data.popitem(last=False)
        return True

    def get(self, key):
        if key in self.data:
            self.data.move_to_end(key)
            return self.data[key]
        return None


def test_cache():
    c = Cache(2)
    key = (1, "acl-a", "v1", "june", "q")
    generation = c.generation
    c.put(key, generation, 123)
    results = {"hit": c.get(key) == 123}
    for n, name in enumerate(("tenant", "acl", "model", "period", "query")):
        other = list(key)
        other[n] = None
        results[name] = c.get(tuple(other)) is None
    c.put(("other",), generation, 2)
    c.get(key)
    c.put(("new",), generation, 3)
    results["bounded"] = c.get(("other",)) is None and len(c.data) == 2
    c.invalidate()
    results["lateWrite"] = not c.put(key, generation, 4)
    results["invalidated"] = c.get(key) is None
    assert all(results.values())
    return results


def run(db):
    rng = np.random.default_rng(340)
    data = norm(rng.normal(size=(N, D)).astype("float32"))
    db.execute("CREATE EXTENSION vector")
    version = db.execute(
        "SELECT extversion FROM pg_extension WHERE extname='vector'"
    ).fetchone()[0]
    db.execute("SET maintenance_work_mem='48MB'")
    db.execute("SET max_parallel_maintenance_workers=0")
    db.execute("CREATE TABLE docs(id int,tenant int,embedding vector(64))")
    with db.cursor().copy("COPY docs FROM STDIN") as copy:
        for i, x in enumerate(data):
            copy.write_row((i, i % TENANTS, vector(x)))
    db.execute("CREATE TABLE parts (LIKE docs) PARTITION BY LIST (tenant)")
    for i in range(TENANTS):
        db.execute(f"CREATE TABLE p{i} PARTITION OF parts FOR VALUES IN ({i})")
    db.execute("INSERT INTO parts SELECT * FROM docs")
    sizes = {}
    for table in ("docs", "parts"):
        start = time.perf_counter()
        db.execute(
            f"CREATE INDEX ON {table} USING hnsw (embedding vector_cosine_ops) WITH (m=12,ef_construction=64)"
        )
        db.execute(f"ANALYZE {table}")
        sizes[table + "Ms"] = round((time.perf_counter() - start) * 1000)
        rels = [table] if table == "docs" else [f"p{i}" for i in range(TENANTS)]
        sizes[table + "Bytes"] = sum(
            db.execute("SELECT pg_total_relation_size(%s)", (rel,)).fetchone()[0]
            for rel in rels
        )
    scale = np.max(np.abs(data), axis=1, keepdims=True) / 127
    quant = np.rint(data / scale).astype(np.int8)
    sizes.update(fp32=data.nbytes, int8=quant.nbytes + scale.nbytes)
    emit(n=N, d=D, tenants=TENANTS, version=version, cache=test_cache(), **sizes)
    for i in range(48):
        tenant = i % TENANTS
        subset = np.arange(tenant, N, TENANTS)
        query = norm(rng.normal(size=D).astype("float32"))
        raw = vector(query)
        hits = {}
        times = {}
        plans = {}
        for name in np.roll(
            ["exact", "global40", "global200", "part40", "int8"], i % 5
        ):
            if name == "int8":
                start = time.perf_counter_ns()
                approx = (quant[subset] @ query) * scale[subset, 0]
                hits[name] = subset[np.argsort(-approx)[:10]].tolist()
            else:
                table = "parts" if name == "part40" else "docs"
                db.execute("SET enable_seqscan=" + ("on" if name == "exact" else "off"))
                db.execute(
                    "SET enable_indexscan=" + ("off" if name == "exact" else "on")
                )
                db.execute(
                    "SET hnsw.ef_search=" + ("200" if name == "global200" else "40")
                )
                sql = f"SELECT id FROM {table} WHERE tenant=%s ORDER BY embedding <=> %s::vector LIMIT 10"
                args = (tenant, raw)
                if i == 0:
                    plans[name] = [
                        r[0] for r in db.execute("EXPLAIN (COSTS OFF) " + sql, args)
                    ]
                start = time.perf_counter_ns()
                hits[name] = [r[0] for r in db.execute(sql, args, prepare=False)]
            times[name] = round((time.perf_counter_ns() - start) / 1e6, 4)
        emit(q=i, tenant=tenant, hits=hits, ms=times, plans=plans)


if __name__ == "__main__":
    with psycopg.connect(
        host="school-db",
        user="postgres",
        password=os.environ["POSTGRES_PASSWORD"],
        autocommit=True,
    ) as db:
        run(db)
