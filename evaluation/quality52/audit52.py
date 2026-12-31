"""Read-only comparison of phase 52 results. Standard library only, no network."""
import hashlib
import json
import math
import re
import statistics
import unicodedata
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).parent
ARMS = ("RERAG", "ADVANCED")
PROBES = ("B13", "B15", "B35", "T05", "T07", "T13", "C1", "C2", "C3", "H18", "H44")


def read(name):
    return [json.loads(line) for line in (ROOT / (name + ".jsonl")).read_text("utf8").splitlines()]


def verify(folder="", size=48):
    directory = ROOT / folder
    manifest = json.loads((directory / "freeze52.json").read_text("utf8"))
    for row in (directory / "baseline.sha256").read_text("utf8").splitlines():
        digest, name = row.split()
        assert manifest.setdefault(name, digest) == digest
    for name, digest in manifest.items():
        assert hashlib.sha256((directory / name).read_bytes()).hexdigest() == digest, name
    docs = {row["documentId"]: row["content"] for row in read(folder + "docs52")}
    gold = read(folder + "blind52")
    assert len(gold) == len({q["id"] for q in gold}) == len({q["question"] for q in gold}) == size
    prefix = {"": "U", "confirm/": "V", "locked/": "X"}[folder]
    assert {q["id"] for q in gold} == {f"{prefix}{i:02}" for i in range(1, size + 1)}
    for q in gold:
        task = (int(q["id"][1:]) - 1) % 4
        assert q["unsupported"] == (task == 3)
        if task != 3:
            assert len(q["expected"]) == (3 if task == 2 else 1)
    assert len(docs) == size // 4 and set(docs) == {q["doc"] for q in gold}
    assert set(Counter(q["doc"] for q in gold).values()) == {4}
    assert sorted(Counter(q["scene"] for q in gold).values()) == [size // 3] * 3
    assert sorted((r["doc"], r["chunks"]) for r in read(folder + "released")) == sorted((d, 4) for d in docs)
    for q in gold:
        assert all(fact in docs[q["doc"]] for fact in q["expected"])
        assert docs[q["doc"]].splitlines()[0].removeprefix("# ") in q["question"]
    subjects = {content.splitlines()[0] for content in docs.values()}
    assert len(subjects) == len(docs)
    for corpus, cases in [("../mainline/documents", "../mainline/blind"),
                          ("../generalization51/docs51", "../generalization51/blind51"),
                          ("../generalization51/confirm/docs51", "../generalization51/confirm/blind51")]:
        assert subjects.isdisjoint(row["content"].splitlines()[0] for row in read(corpus))
        assert {q["question"] for q in gold}.isdisjoint(q["question"] for q in read(cases))
    prior = {"": (), "confirm/": ("",), "locked/": ("", "confirm/")}[folder]
    for other in prior:
        assert subjects.isdisjoint(row["content"].splitlines()[0] for row in read(other + "docs52"))
        assert {q["question"] for q in gold}.isdisjoint(q["question"] for q in read(other + "blind52"))
    if folder == "locked/":
        assert {q["question"] for q in gold}.isdisjoint(q["question"] for q in read("transfer52"))
    return {q["id"]: q for q in gold}


def steps(row):
    raw = row.get("steps") or []
    return raw.split(",") if isinstance(raw, str) else raw


def percentile(values):
    return sorted(values)[math.ceil(.95 * len(values)) - 1] if values else None


def score(rows):
    times = [r["ms"] for r in rows if r.get("ms") is not None]
    first = [r["first"] for r in rows if r["sse"] and r.get("first") is not None and r["first"] >= 0]
    return dict(total=len(rows), passed=sum(r["ok"] for r in rows),
                medianMs=statistics.median(times) if times else None, p95ms=percentile(times),
                firstCount=len(first), firstP95ms=percentile(first),
                passedIn500ms=sum(r["ok"] and r["ms"] <= 500 for r in rows))


def detail(rows):
    routes = Counter(action for r in rows for action in set(steps(r)))
    return dict(**score(rows), json=score([r for r in rows if not r["sse"]]),
                sse=score([r for r in rows if r["sse"]]),
                cached=sum(bool(r.get("cached")) for r in rows), routes=routes,
                failed=[dict(id=r["id"], sse=r["sse"], reason=r.get("reason") or r.get("error") or r["outcome"])
                        for r in rows if not r["ok"]])


def measured(name, count):
    records = read(name)
    assert len(records) == count
    assert all(r.get("trace") and r.get("cached") is False for r in records), name
    assert len({r["trace"] for r in records}) == count
    return records


def legacy(name):
    rows = measured(name, 300)
    assert {r["id"] for r in rows} == {q["id"] for q in read("../mainline/blind")}
    assert all(r["sse"] == bool(int(r["id"][1:]) % 2) for r in rows)
    buckets = {key: score([r for r in rows if key in steps(r)])
               for key in ("INTENT_LITERAL", "INTENT_SEMANTIC_MATCHED", "SCOPED_ES_DIRECT")}
    return dict(**detail(rows), buckets=buckets)


def paired(before, after, elapsed="ms"):
    """Compare identical tasks and protocols, separating route changes from speedups."""
    def by_id(name):
        rows = {}
        for record in read(name):
            key = record["id"], record["strategy"] if "strategy" in record else "default", record["sse"]
            assert key not in rows
            rows[key] = dict(record, ms=record[elapsed])
        return rows

    def intent(row):
        return next((s.removeprefix("INTENT_") for s in steps(row) if s.startswith("INTENT_")), "OTHER")

    old, new = by_id(before), by_id(after)
    assert old.keys() == new.keys()
    groups = defaultdict(list)
    for key in sorted(old):
        groups[intent(old[key]) + " -> " + intent(new[key])].append(key)
    result = {}
    for group, keys in sorted(groups.items()):
        result[group] = dict(before=score([old[k] for k in keys]), after=score([new[k] for k in keys]),
                             faster=sum(new[k]["ms"] < old[k]["ms"] for k in keys),
                             medianSavedMs=statistics.median(old[k]["ms"] - new[k]["ms"] for k in keys),
                             gained=[k for k in keys if new[k]["ok"] and not old[k]["ok"]],
                             regressed=[k for k in keys if old[k]["ok"] and not new[k]["ok"]])
    return result


def caller(name):
    """Use the same pass rule, include 429 attempts and retry waits in per-user latency."""
    original = legacy(name)
    data = read(name)
    for r in data:
        assert 0 <= len(r["waitSeconds"]) <= 3
        assert all(0 <= n <= 62 for n in r["waitSeconds"])
        assert r["clientMs"] + 1 >= r["ms"] + 1000 * sum(r["waitSeconds"])
    delays = sorted(r["clientMs"] for r in data)
    return dict(lastAttempt=original, caller=score([dict(r, ms=r["clientMs"]) for r in data]),
                p99ms=delays[math.ceil(.99 * len(delays)) - 1], maxMs=delays[-1],
                retries=sum(len(r["waitSeconds"]) for r in data),
                waited=[dict(id=r["id"], waitSeconds=r["waitSeconds"], ms=r["clientMs"])
                        for r in data if r["waitSeconds"]])


def check_answer(row):
    if row["ok"] and row["outcome"] == "ANSWER_READY":
        assert row["refs"] and row["text"] and all(row["found"]) and all(row["said"])
        if row["strategy"] == "ADVANCED":
            assert {"GENERATE", "CLAIM_AUDIT"}.issubset(steps(row))
    if row["outcome"] == "REFUSED":
        assert not row["text"] and not row["refs"]


def check_task(row, case):
    """Recompute the answer-side coverage and decision from the archived public response."""
    def normal(text):
        return re.sub(r"[\s，。；：:、\[\]]+", "", unicodedata.normalize("NFKC", text)).lower()

    check_answer(row)
    refs = row["refs"]
    assert all(ref.startswith(case["doc"] + ":") for ref in refs)
    assert len(row["found"]) == len(case["expected"])
    said = [normal(value) in normal(row["text"]) for value in case["expected"]]
    assert row["said"] == said
    if case["unsupported"]:
        passed = row["outcome"] == "REFUSED" and row["reason"] == "NO_EVIDENCE" and not row["text"] and not refs
    else:
        passed = row["outcome"] == "ANSWER_READY" and all(said) and all(row["found"])
    if passed and row["outcome"] == "ANSWER_READY":
        markers = set(map(int, re.findall(r"\[(\d+)]", row["text"])))
        assert markers == set(range(1, len(refs) + 1))
    assert passed == row["ok"], row["id"]


def control(name):
    rows = measured(name, 22)
    assert {(r["id"], r["sse"]) for r in rows} == {(k, s) for k in PROBES for s in (True, False)}
    for r in rows:
        assert r["strategy"] == ("RERAG" if r["id"].startswith("H") else "ADVANCED")
        check_answer(r)
    return dict(**detail(rows), targets=detail([r for r in rows if r["id"] in ("B13", "T05")]))


def blind(name, gold):
    rows = measured(name, 2 * len(gold))
    result = {}
    for arm in ARMS:
        part = [r for r in rows if r["strategy"] == arm]
        assert len(part) == len(gold) and {r["id"] for r in part} == set(gold)
        for r in part:
            q = gold[r["id"]]
            slot = (int(q["id"][1:]) - 1) // 4 % 4
            assert r["sse"] == ((slot in (0, 3)) ^ (arm == "ADVANCED"))
            check_task(r, q)
        tasks = {task: score([r for r in part if (int(r["id"][1:]) - 1) % 4 == index])
                 for index, task in enumerate(("quantity", "authority", "multi", "unsupported"))}
        scenes = {scene: score([r for r in part if gold[r["id"]]["scene"] == scene])
                  for scene in sorted({q["scene"] for q in gold.values()})}
        extras = [r["id"] for r in part if len(r["refs"]) > len(gold[r["id"]]["expected"])]
        result[arm] = dict(**detail(part), byTask=tasks, byScene=scenes, extraCitations=extras)
    return result


def sensitivity(name, gold):
    review = json.loads((ROOT / "review52.json").read_text("utf8"))
    changed = set(review["unsupported"])
    assert changed.issubset(gold) and all(not gold[k]["unsupported"] for k in changed)
    result = {}
    for arm in ARMS:
        data = [r for r in read(name) if r["strategy"] == arm]
        unchanged = [r for r in data if r["id"] not in changed]
        for r in data:
            if r["id"] in changed:
                r["ok"] = (r["outcome"] == "REFUSED" and r["reason"] == "NO_EVIDENCE"
                           and not r["refs"] and not r["text"])
        result[arm] = dict(reviewed=score(data), unchanged=score(unchanged),
                           abstained=score([r for r in data if r["id"] in changed]))
    return result


def challenge(name):
    data = measured(name, 24)
    assert {(r["id"], r["sse"]) for r in data} == {
        (f"D{i:02}", stream) for i in range(1, 13) for stream in (True, False)}
    for r in data:
        assert r["strategy"] == "ADVANCED"
        check_answer(r)
    return detail(data)


def transfer(first, second):
    digest, name = (ROOT / "transfer52.sha256").read_text().split()
    assert name == "transfer52.jsonl" and hashlib.sha256((ROOT / name).read_bytes()).hexdigest() == digest
    tasks = read("transfer52")
    subjects = {r["documentId"]: r["content"] for r in read("docs52") + read("confirm/docs52")}
    assert len(tasks) == len({q["question"] for q in tasks}) == 18
    assert {q["id"] for q in tasks} == {f"W{i:02}" for i in range(1, 19)}
    assert {q["doc"] for q in tasks} == set(subjects)
    original = list(first.values()) + list(second.values())
    for q in tasks:
        assert len(set(q["expected"])) == 2 and not q["unsupported"]
        assert subjects[q["doc"]].splitlines()[0][2:] in q["question"]
        assert all(value in subjects[q["doc"]] for value in q["expected"])
        assert all(q["question"] != other["question"] and
                   (q["doc"] != other["doc"] or not set(q["fields"]).issubset(other["fields"]))
                   for other in original)
    rows = measured("transfer-v525", 36)
    gold = {q["id"]: q for q in tasks}
    result = {}
    for arm in ARMS:
        subset = [r for r in rows if r["strategy"] == arm]
        assert len(subset) == 18 and {r["id"] for r in subset} == {q["id"] for q in tasks}
        for r in subset:
            assert r["sse"] == (bool(int(r["id"][1:]) % 2) ^ (arm == "ADVANCED"))
            check_task(r, gold[r["id"]])
        result[arm] = detail(subset)
    return result


def report():
    gold = verify()
    confirm = verify("confirm/", 24)
    locked = verify("locked/", 48)
    variants = ("before", "v522", "v523", "stable", "v525")
    results = {tag: blind("blind-" + tag, gold) for tag in variants}
    for arm in ARMS:
        for tag in variants[1:]:
            old, new = [{r["id"] for r in results[which][arm]["failed"]} for which in ("before", tag)]
            results[tag][arm].update(gained=sorted(old - new), regressed=sorted(new - old),
                                     stillFailing=sorted(old & new))
    historic = {"phase50": legacy("../mainline/release50"),
                "phase51": legacy("../generalization51/regression300-audit")}
    historic.update({tag: legacy("legacy-" + tag) for tag in variants})
    return dict(legacy=historic,
                control={tag: control("control-" + tag) for tag in
                         ("before", "alpha", "v522", "v522warm", "v523", "v523warm", "stable", "stablewarm", "v525", "v525warm")},
                challenge={tag: challenge("challenge-" + tag) for tag in variants[1:]},
                blind=results, sensitivity={tag: sensitivity("blind-" + tag, gold) for tag in results},
                confirm={tag: blind("confirm/blind-" + tag, confirm)
                         for tag in ("before", "v523", "stable", "v525")},
                transfer=transfer(gold, confirm),
                paired=dict(legacy=paired("legacy-before", "legacy-v525"),
                            caller=paired("locked/caller-before", "locked/caller-v525", "clientMs"),
                            locked=paired("locked/blind-before", "locked/blind-v525")),
                caller={tag: caller("locked/caller-" + tag) for tag in ("before", "v525")},
                locked={tag: blind("locked/blind-" + tag, locked) for tag in ("before", "v525")})


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Run without -O to check archive integrity")
    print(json.dumps(report(), indent=2, ensure_ascii=False, sort_keys=True))
