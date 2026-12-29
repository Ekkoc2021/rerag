"""Reconstruct open-loop arrivals and check the actual citations against the frozen tasks."""

from collections import Counter
from math import ceil
from pathlib import Path
from statistics import mean, median

from measure import includes
from peak import IDS
from report import read
from scenario import DOCS, GRANTS, TASKS
from suite import LIMITS, site_tasks

ROOT = Path(__file__).with_name("reports")
DIRECTORY = ROOT / "s26"
TASK = {t.id: t for t in TASKS}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def rows(name):
    return read(DIRECTORY / f"s26-{name}.jsonl")


def missed(records):
    """HTTP durations omit local setup time. A positive remainder proves the slot was occupied."""
    start = records[0]
    sent = [r for r in records if "id" in r]
    for slot in sorted(r["slot"] for r in records if r.get("skipped") == "busy"):
        planned = slot * start["interval"] * 1000
        active = {
            r["slot"]: r["arrivedMs"] + r["ms"] - planned
            for r in sent
            if r["slot"] < slot and r["arrivedMs"] <= planned < r["arrivedMs"] + r["ms"]
        }
        yield (
            slot,
            start["ids"][slot % len(start["ids"])],
            sorted(active),
            round(min(active.values())) if active else None,
        )


def check_scope(row, task, docs=DOCS):
    grants = GRANTS[row["actor"]]
    allowed = {task.prefix + k for k, (space, _) in docs.items() if space in grants}
    for doc in row["docs"] + row.get("candidates", []) + row.get("eligible", []):
        if (
            task.region == "meeting20"
            and "staff" in grants
            and doc.startswith("meeting-exp-")
        ):
            continue
        require(doc in allowed, "Out-of-scope source: " + doc)


def stats(records, expected=54):
    start, *body, end = records
    require(start["snapshot"] == end["snapshot"], "Snapshot changed")
    require(
        start["ids"] == IDS and start["interval"] == 0.5 and start["maxActive"] == 3,
        "Schedule changed",
    )
    slots = [r["slot"] for r in body if "slot" in r]
    require(
        start["planned"] == expected and sorted(slots) == list(range(expected)),
        "Incomplete or duplicate slots",
    )
    sent = [r for r in body if "id" in r]
    require(
        len(sent) == end["sent"]
        and len(sent) + sum("skipped" in r for r in body) == expected,
        "Arrival count mismatch",
    )
    for r in sent:
        key = IDS[r["slot"] % len(IDS)]
        require(
            key == r["id"] and r["actor"] == TASK[key].actor, "Wrong task or principal"
        )
        check_scope(r, TASK[key])
        if r["correct"]:
            require(
                r["status"] == 200 and not r["reason"] and r["answer"], "Missing answer"
            )
            require(
                set(TASK[key].refs).issubset(r["docs"])
                and all(includes(r["answer"], w) for w in TASK[key].terms),
                "Citation or fact missing",
            )
    ok = sum(r["correct"] for r in sent)
    require(ok == end["passed"], "Pass count mismatch")
    require(
        Counter(str(r["status"]) for r in sent) == end["statuses"],
        "Status count mismatch",
    )
    times = sorted(r["ms"] for r in sent)

    def total(field):
        return (
            sum(r[field] for r in sent)
            if sent and all(r.get(field) is not None for r in sent)
            else None
        )

    return {
        "planned": expected,
        "sent": len(sent),
        "passed": ok,
        "rate": round(ok / expected * 100, 2),
        "p50": round(median(times)) if times else None,
        "p95": round(times[ceil(0.95 * len(times)) - 1]) if times else None,
        "avg": round(mean(times)) if times else None,
        "calls": total("calls"),
        "tokens": total("tokens"),
        "exact": sum(r.get("effective") == "VERIFIED" for r in sent)
        if any("effective" in r for r in sent)
        else None,
        "cached": sum(bool(r.get("cached")) for r in sent),
        "degraded": sum(bool(r["degraded"]) for r in sent),
        "errors": sum(r["status"] != 200 for r in sent),
        "minMiB": min(r["metrics"]["MemAvailable"] for r in records if "metrics" in r),
    }


def quality(records):
    start, end = records
    run = end["run"]
    require(
        run["id"] == start["submitted"]
        and run["status"] == "COMPLETE"
        and not run["stale"],
        "Incomplete job",
    )
    results = end["results"]
    require(
        start["dataset"] == "meeting20"
        and run["candidate"] == "course-guide@1"
        and len(results) == 30
        and {r["example"] for r in results} == set(TASK),
        "Dataset or candidate drift",
    )
    m = run["summary"]["candidate"]
    missing = []
    joint = []
    refused = 0
    for r in results:
        task = TASK[r["example"]]
        citations = {
            c["id"].split(":")[0]
            for c in r["citations"]
            if c["matched"] and c["version"] == 1
        }
        check_scope(
            {
                "actor": task.actor,
                "docs": [c["id"].split(":")[0] for c in r["citations"]],
            },
            task,
        )
        if task.refs and not set(task.refs).issubset(citations):
            missing.append(task.id)
        if (
            not task.refs
            and r["reason"] == "NO_EVIDENCE"
            and not r["answer"]
            and not r["citations"]
        ):
            refused += 1
        if not (r["passed"] and r["judgment"] and r["judgment"]["passed"]):
            joint.append(task.id)
    require(
        m["refused"] == refused
        and m["covered"] == 24 - len(missing)
        and m["semantic"]["joint"] == 30 - len(joint),
        "Unexpected quality score",
    )
    return {
        "version": run["pipeline"],
        "covered": m["covered"],
        "joint": m["semantic"]["joint"],
        "refused": m["refused"],
        "missing": missing,
        "failed": joint,
        "tokens": m["tokens"],
        "judgeTokens": m["semantic"]["tokens"],
        "p95": m["p95"],
        "blockers": run["summary"]["blockers"],
    }


def audit_paths(name, records, traces):
    uncached = [r for r in records if "id" in r and not r["cached"]]
    arrivals = {r["trace"]: r for r in uncached}
    require(len(arrivals) == len(uncached) and all(arrivals), "Invalid or reused trace")
    actual = [r for r in traces if r["run"] == name]
    require(
        len(actual) == len(arrivals) == len({r["trace"] for r in actual}),
        "Missing or duplicate trace",
    )
    for r in actual:
        a = arrivals.get(r["trace"])
        require(a and (a["slot"], a["id"]) == (r["slot"], r["id"]), "Trace mismatch")
        global_query = r["id"] == "G06"
        backend = "GRAPH_GLOBAL" if global_query else "GRAPH_LOCAL"
        require(backend in r["mode"].split("/"), "Unexpected backend")
        if global_query:
            require("VERIFIED_RELATIONS" not in r["steps"], "Global mode was changed")
    return Counter(r["steps"][0] for r in actual)


def scope_results(data):
    require(data[0]["snapshot"] == data[-1]["snapshot"], "Scope snapshot changed")
    tasks = {}
    for i in range(1, 10):
        cases, docs = site_tasks(i)
        hops = [t for t in cases if t.id.startswith("G")]
        tasks.update({("original", t.id): (t, docs) for t in hops})
        tasks.update({("selected-site", t.id): (t, docs) for t in hops[:4]})
    for label in ("expired", "denied", "no-such-device", "unrelated"):
        task = TASK["O01" if label == "unrelated" else "G01"]
        tasks[(label, task.id)] = (task, DOCS)
    records = data[1:-1]
    require(
        len(records) == len(tasks)
        and {(r["case"], r["id"]) for r in records} == set(tasks),
        "Incomplete or duplicate cases",
    )
    for r in records:
        case = r["case"]
        task, docs = tasks[case, r["id"]]
        require(
            r["actor"] == ("operator" if case == "denied" else task.actor),
            "Actor drift",
        )
        check_scope(r, task, docs)
        if case in ("expired", "denied", "no-such-device"):
            require(
                r["correct"]
                and r["reason"] == "NO_EVIDENCE"
                and not r["answer"]
                and not r["docs"]
                and not r["eligible"],
                "Unsafe refusal",
            )
        elif r["correct"]:
            require(
                set(task.refs).issubset(r["docs"])
                and all(includes(r["answer"], w) for w in task.terms),
                "Missing site evidence",
            )
    return {
        key: [r for r in records if r["case"] == key]
        for key in dict.fromkeys(r["case"] for r in records)
    }


def release_gates():
    checks = {}
    snapshot = rows("release-formal")[0]["snapshot"]
    reference = rows("before-formal")[0]["snapshot"]
    require(
        reference["epoch"] == snapshot["epoch"]
        and reference["pipeline"].split("/")[-1] == snapshot["pipeline"].split("/")[-1],
        "Knowledge changed between baseline and release",
    )
    for name in ("hops-1", "hops-2"):
        for label, expected in (("before", reference), ("control", snapshot)):
            group = rows(label + "-" + name)
            require(
                group[0]["snapshot"] == expected
                and all(r["variant"] == "D" for r in group if "id" in r),
                "Different D control protocol",
            )
    for name in ("hops-1", "hops-2", "formal", "soak"):
        data = rows("release-" + name)
        require(data[0]["snapshot"] == snapshot, "Different release snapshots")
        result = stats(data, 360 if name == "soak" else 54)
        require(
            all(
                r["variant"] == ("GRAPH" if name == "formal" else "VERIFIED")
                for r in data
                if "id" in r
            ),
            "Unexpected release arm",
        )
        checks[name] = (
            result["rate"] >= LIMITS["steadyMinPlannedPercent"]
            and result["p95"] <= LIMITS["maxP95Ms"]
            and not result["errors"]
            and not result["degraded"]
            and not result["cached"]
        )
    scope = rows("release-scope")
    require(scope[0]["snapshot"] == snapshot, "Different scope snapshot")
    for case, group in scope_results(scope).items():
        checks[case] = (
            sum(r["correct"] for r in group) * 100 >= len(group) * LIMITS["minPercent"]
        )
    for label in ("release", "confirm"):
        data = rows(label + "-judge-meeting20")
        run = data[-1]["run"]
        require(
            run["dataset"] == rows("before-judge-meeting20")[-1]["run"]["dataset"],
            "Dataset version changed",
        )
        require(
            all(run[k] == snapshot[k] for k in snapshot), "Different quality snapshot"
        )
        m = quality(data)
        checks[label] = (
            m["covered"] == 24
            and m["refused"] == 6
            and not m["blockers"]
            and m["joint"] * 100 >= LIMITS["minPercent"] * 30
        )
    return checks


def summarize():
    original = read(ROOT / "s24" / "s24-hops.jsonl")
    print("s24", stats(original))
    for slot, key, occupied, wait in missed(original):
        print(slot, key, occupied, wait)
    for path in sorted(DIRECTORY.glob("*.jsonl")):
        name = path.stem.removeprefix("s26-")
        data = read(path)
        if "planned" in data[0]:
            print(name, stats(data, 360 if name.endswith("-soak") else 54))
        elif "submitted" in data[0]:
            print(name, quality(data))
        elif name.endswith("-scope"):
            for case, group in scope_results(data).items():
                print(
                    name,
                    case,
                    len(group),
                    sum(r["correct"] for r in group),
                    Counter(r["effective"] for r in group),
                    [r["id"] for r in group if not r["correct"]],
                )
    for name in ("before", "final", "release"):
        traces = rows("release-paths" if name == "release" else "formal-paths")
        print(name, audit_paths(name, rows(name + "-formal"), traces))
    gates = release_gates()
    print("Stage 26 gates", gates)
    require(all(gates.values()), "One or more gates on hold")


if __name__ == "__main__":
    summarize()
