"""Offline checks and expansion gates, including planned (not only sent) arrivals."""

from collections import Counter
from hashlib import sha256
from math import ceil
from pathlib import Path
from statistics import median

from report import load, read, totals
from scenario import GRANTS
from suite import LIMITS, PARTITIONS, manifest, partition, site_tasks

ROOT = Path(__file__).parent
DIR = ROOT / "reports" / "s24"
ARMS = ["A", "D", "ROUTED"]


def data(name):
    return read(DIR / ("s24-" + name + ".jsonl"))


def verify():
    content = manifest()
    assert content == (ROOT / "suite.jsonl").read_bytes()
    install = data("install")
    assert sha256(content).hexdigest() == install[0]["manifest"]
    additions = install + (
        data("resume") if (DIR / "s24-resume.jsonl").exists() else []
    )
    docs = [x for x in additions if "document" in x]
    assert len({r["document"] for r in docs}) == len(docs) == 99
    assert len([r for r in additions if "dataset" in r]) == 9
    assert sum(d["graph"]["relations"] for d in docs if d.get("graph")) == 36
    writes = [x["writeMs"] for x in docs if x["writeMs"] is not None]
    graphs = [x["buildMs"] for x in docs if x["buildMs"] is not None]
    print(
        "write",
        len(writes),
        median(writes),
        "build",
        len(graphs),
        median(graphs),
        "sync",
        additions[-1],
    )
    for group in PARTITIONS:
        rows = load(DIR / ("s24-" + group + ".jsonl"))
        assert data(group)[0]["snapshot"] == additions[-1]["after"]
        tasks = {t.id: t for t in partition(group)}
        assert {(r["id"], r["variant"]) for r in rows} == {
            (k, a) for k in tasks for a in ARMS
        }
        # Check every reached document against its ACTUAL task scope, including rejected candidates.
        allowed = {}
        for i in PARTITIONS[group]:
            cases, sources = site_tasks(i)
            for t in cases:
                allowed[t.id] = {
                    t.prefix + k
                    for k, (space, _) in sources.items()
                    if space in GRANTS[t.actor]
                }
        for r in rows:
            t = tasks[r["id"]]
            assert t.actor == r["actor"]
            if r["correct"]:
                assert r["status"] == 200
                if t.refs:
                    assert r["answer"] and not r["reason"]
                    assert not r["termsMissing"] and not r["refsMissing"]
                    assert set(t.refs).issubset(r["docs"])
                else:
                    assert (
                        not r["answer"]
                        and not r["docs"]
                        and r["reason"] == "NO_EVIDENCE"
                    )
            for doc in r["candidates"] + r["eligible"] + r["docs"]:
                if (
                    doc.startswith("meeting-exp-")
                    and t.region == "meeting20"
                    and "staff" in GRANTS[t.actor]
                ):
                    continue
                if doc not in allowed[t.id]:
                    raise ValueError(f"Unexpected document for {t.id}")
        yield group, rows


def summary(rows):
    totals_by_arm = {}
    for arm in ARMS:
        group = [r for r in rows if r["variant"] == arm]
        m = totals(group)
        cost = (
            round(m["tokens"] / m["correct"], 2)
            if m["tokens"] is not None and m["correct"]
            else None
        )
        negative = [r for r in group if r["id"].startswith("N")]
        risk = sum(bool(r["answer"] or r["docs"]) for r in negative)
        gates = {
            "accuracy": m["correct"] * 100 >= m["n"] * LIMITS["minPercent"],
            "latency": m["p95"] <= LIMITS["maxP95Ms"],
            "budget": cost is not None and cost <= LIMITS["maxTokensPerSuccess"],
            "refusal": risk <= LIMITS["maxUnsafe"]
            and all(r["correct"] for r in negative),
        }
        m.update(
            tokensPerSuccess=cost,
            unsafe=risk,
            refused=sum(r["correct"] for r in negative),
            blockers=[k for k, ok in gates.items() if not ok],
            failed=dict(Counter(r["id"][0] for r in group if not r["correct"])),
        )
        totals_by_arm[arm] = m
    return totals_by_arm


def curve(rows):
    header, *body, end = rows
    samples = [r for r in body if "id" in r]
    slots = [r["slot"] for r in body if "slot" in r]
    assert sorted(slots) == list(range(header["planned"]))
    assert len(samples) == end["sent"]
    ok = sum(r["correct"] for r in samples)
    assert end["passed"] == ok
    resources = [r["metrics"] for r in rows if "metrics" in r]
    times = sorted(r["ms"] for r in samples)
    raw = [r["tokens"] for r in samples]
    return {
        "plan": len(slots),
        "sent": len(samples),
        "ok": ok,
        "skip": len(slots) - len(samples),
        "p50": round(median(times)) if times else None,
        "p95": round(times[ceil(0.95 * len(times)) - 1]) if times else None,
        "tokensPerSuccess": round(sum(raw) / ok) if ok and None not in raw else None,
        "statuses": end["statuses"],
        "minAvailableMiB": min(m["MemAvailable"] for m in resources),
        "maxLoad1": max(m["load1"] for m in resources),
        "seconds": end["wall"],
        "plannedPass": ok * 100 >= len(slots) * LIMITS["steadyMinPlannedPercent"],
    }


def outcome():
    result = {}
    all_rows = []
    for name, rows in verify():
        all_rows += rows
        result[name] = summary(rows)
    result["all"] = summary(all_rows)
    result["pressure"] = {k: curve(data(k)) for k in ("simple", "hops", "steady")}
    judge = data("judge-meeting20")[-1]
    result["semantic"] = judge["run"]["summary"]["candidate"]["semantic"]
    result["disagreements"] = [
        r["example"]
        for r in judge["results"]
        if r["judgment"] and r["passed"] != r["judgment"]["passed"]
    ]
    # Operational signoff is independent of these numeric checks.
    result["needsReview"] = LIMITS["requireIndependentReview"]
    return result


if __name__ == "__main__":
    for k, v in outcome().items():
        print(k, v)
