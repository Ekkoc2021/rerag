"""Recompute results locally with the Python standard library. No model credentials needed."""

import json
import sys
from pathlib import Path
from statistics import mean, median

ROOT = Path(__file__).resolve().parent


def read(name):
    return json.loads((ROOT / (name + ".json")).read_text("utf8"))


def rows(name):
    return [
        json.loads(s)
        for s in (ROOT / f"reports/{name}.jsonl").read_text("utf8").splitlines()
    ]


def check(condition, reason):
    if not condition:
        raise ValueError(reason)


def summarize(results, labels):
    check(
        len(results) == len(labels) and {x["key"] for x in results} == set(labels),
        "query set",
    )
    for method in results[0]["ranks"]:
        bad = []
        rr = []
        for x in results:
            hits = x["ranks"][method]
            check(len(set(hits)) == len(hits), method)
            required = labels[x["key"]]
            rr.append(next((1 / i for i, h in enumerate(hits, 1) if h in required), 0))
            if not set(required) <= set(hits[:3]):
                bad.append(x["key"])
        print(
            method,
            len(rr) - len(bad),
            "/",
            len(rr),
            "full@3, MRR@5",
            round(mean(rr), 3),
            "miss",
            ",".join(sorted(bad)[:7]),
        )


def review30():
    corpus = read("school")
    header, *results = rows("stage30")
    ids = [d["id"] + f"-{i}" for d in corpus["docs"] for i in (1, 2, 3)]
    check(header["ids"] == ids, "index")
    bg = rows("background30")
    check([r["id"] for r in bg] == [d["id"] for d in corpus["docs"]], "context")
    for x, q in zip(results, corpus["queries"], strict=True):
        check(x["q"] == q["q"] and x["key"] == q["key"], "question")
        for method, v in x["ranks"].items():
            check(len(v) == 5 and set(v) <= set(ids), method)
        check(set(x["ranks"]["mmr"]) <= set(x["pool"]), "pool")
    print(
        "context tokens",
        sum(x["usage"]["total_tokens"] for x in bg),
        "index ms",
        header["buildMs"],
        "median ms",
        median(x["ms"] for x in results),
    )
    summarize(results, read("school.labels"))


def review31():
    import context as c

    docs = read("school")["docs"]
    c.checks(docs)
    cases = {q: v for _, _, q, v in c.CASES}
    data = rows("stage31")
    for x, task in zip(data, c.tasks(docs), strict=True):
        check(all(x[k] == task[k] for k in task if k != "prompt"), "arm")
        _, selected = c.route(x["q"], docs)
        x["strict"] = c.verify(x["text"], selected) == "SUPPORTED"
        x["typed"] = c.typed_verify(x["text"], selected, x["q"]) == "SUPPORTED"
        x["correct"] = json.loads(x["text"])["value"] == cases[x["q"]]
        check(not x["typed"] or x["correct"], "false acceptance")
    for arm in ("full", "extract"):
        group = [x for x in data if x["arm"] == arm]
        print(
            arm,
            {k: sum(x[k] for x in group) for k in ("strict", "typed", "correct")},
            "prompt",
            sum(x["usage"]["prompt_tokens"] for x in group),
            "median",
            median(x["ms"] for x in group),
            "strict by position",
            [sum(x["strict"] for x in group if x["pos"] == p) for p in (0, 6, 11)],
        )


def review32():
    policy, missing = rows("policy32")
    check(
        policy["id"] == "B01" and "30" in policy["answer"] and policy["citations"],
        "price",
    )
    check(
        missing["id"] == "F01"
        and missing["reason"] == "NO_EVIDENCE"
        and not missing["citations"],
        "availability",
    )
    expected = [
        "ANSWERED",
        "NO_ACTIVE_SLOT",
        "NO_ACTIVE_SLOT",
        "NOT_AVAILABLE",
        "NOT_AVAILABLE",
        "NOT_AVAILABLE",
        "CLARIFY_TICKET",
        "POLICY_UNAVAILABLE",
        "POLICY_UNAVAILABLE",
        "POLICY_UNAVAILABLE",
        "COUNTED",
        "DENIED",
        "HANDOFF",
        "CLARIFY_TICKET",
        "UNSUPPORTED",
        "NOT_AVAILABLE",
        "ANSWERED",
        "POLICY_UNAVAILABLE",
    ]
    data = rows("stage32")
    for i, (x, result) in enumerate(zip(data, expected, strict=True)):
        check(x["case"] == i and x["result"] == result, i)
        if i in (0, 16):
            check(
                x["slot"] == "2026-06-01T02:00:00+00:00" and x["revision"] == 2,
                "latest",
            )
        if i == 16:
            check(
                x["trace"] == policy["trace"] and x["policy"] == policy["answer"],
                "mixed",
            )
        if i == 10:
            check(x["count"] == 2, "count")
        if result not in ("COUNTED", "ANSWERED"):
            check(
                not {"policy", "trace", "slot", "count", "revision"}.intersection(x), i
            )
    print(
        "routing",
        len(data),
        "including unavailable policy, cross-tenant, cancelled, mixed",
    )


def review33():
    train = read("train")
    gold = read("school.labels")
    dev = {k: v for k, v in gold.items() if k not in train}
    check(
        len(train) == len(dev) == 24 and all(gold[k] == v for k, v in train.items()),
        "train",
    )
    header, *data = rows("stage33")
    train_ids = set().union(*train.values())
    check(train_ids.isdisjoint(set().union(*dev.values())), "group split")
    for name, m in header["models"].items():
        for key, p, n in m["examples"]:
            check(
                p in train[key] and n in train_ids and n not in train[key], "negative"
            )
        check(len(m["examples"]) == 30 and m["headNorm"] > 0, "training")
        print(
            name,
            "pairs",
            len(m["examples"]),
            "loss",
            m["loss"][0],
            m["loss"][-1],
            "weights",
            [round(v, 3) for v in m["weights"]],
        )
    for x in data:
        for k, h in x["ranks"].items():
            if k.endswith("Rank"):
                check(set(h) <= set(x["pool"]), "pool")
    summarize(data, dev)


def review34():
    meta, *data = rows("stage34")
    check(all(meta["cache"].values()) and len(data) == 48, "capacity")
    print(meta)
    plans = data[0]["plans"]
    for k, p in plans.items():
        check(("Seq Scan" if k == "exact" else "Index Scan") in str(p), p)
    for k in data[0]["hits"]:
        total = short = 0
        ms = []
        for i, x in enumerate(data):
            hits = x["hits"][k]
            check(
                i == x["q"] and all(n % meta["tenants"] == x["tenant"] for n in hits),
                "tenant",
            )
            check(
                len(set(hits)) == len(hits) <= 10 and len(x["hits"]["exact"]) == 10,
                "unique",
            )
            total += len(set(hits) & set(x["hits"]["exact"]))
            short += len(hits) < 10
            ms.append(x["ms"][k])
        print(k, total, "/480, short", short, "P50", median(ms), "P95", sorted(ms)[45])


def review35():
    import csv

    data = rows("stage35")
    src = read("reports/ocr35")
    check(len(data) == 14 and len(src) == 12, "pages")
    for i, p in enumerate(data[:6]):
        file = ROOT / f"reports/p{i}.png"
        check(file.read_bytes().startswith(bytes.fromhex("89504e47")), "image")
        for ext, name in (("tsv", "raw"), ("clean", "words")):
            ocr = csv.DictReader(src[f"p{i}.{ext}"].splitlines(), delimiter="\t")
            check(
                [r["text"] for r in ocr if r["level"] == "5" and r["text"]] == p[name],
                "ocr",
            )
        check(len(set(p["words"])) == 6 and p["page"] == f"p{i}", "labels")
        if i > 3:
            check(
                p["reason"] == "WIRE"
                and len(p["linked"]) in (1, 4)
                and "paths" not in p,
                "wire",
            )
    seen = set()
    for item in data[6:]:
        a, b, c = item["query"]
        seen.add((a, b, c))
        # First bit swaps relay labels, second swaps destination labels.
        idx = 2 * int(a[-1] != b[-1]) + int(a[-1] != c[-1])
        check(
            item["visual"] == [f"p{idx}"] and item["query"] in data[idx]["paths"],
            "route",
        )
    check(len(seen) == 8, "distinct")
    print(
        "OCR bag",
        sum(x["text"] in x["visual"] for x in data[6:]),
        "visual 8/8, held for review 2/2",
    )


def gate(cells):
    """Locked before scoring the 24-question holdout. Only the primary arm counts."""
    return (
        len(cells[1, 1]) + len(cells[0, 1]) >= 23
        and bool(cells[0, 1])
        and not cells[1, 0]
    )


def review36():
    import hashlib
    import random
    from collections import Counter, defaultdict

    from extract import jobs, render

    header, *data = rows("stage36")
    corpus = read("unseen")
    gold = read("unseen.labels")
    for f, digest in header["sha"].items():
        check(
            hashlib.sha256((ROOT / f).read_bytes().replace(b"\r\n", b"\n")).hexdigest()
            == digest,
            f,
        )
    universe = [f"{d['id']}-{i}" for d in corpus["docs"] for i in (1, 2, 3)]
    check(len(data) == 24 and header["ids"] == universe, "scope")
    diff = defaultdict(list)
    cells = defaultdict(list)
    for item, x in zip(corpus["queries"], data, strict=True):
        key = x["key"]
        check(key == item["key"] and x["q"] == item["q"], "question")
        check(
            all(
                len(top) == 5 and set(top) <= set(universe)
                for top in x["ranks"].values()
            ),
            "top5",
        )
        check(set(x["ranks"]["mmr"]) <= set(x["pool"]), "selection")
        truth = set(gold[key])
        old = truth <= set(x["ranks"]["hybrid"][:3])
        new = truth <= set(x["ranks"]["mmr"][:3])
        diff[gold[key][0].split("-")[0]].append(int(new) - int(old))
        cells[int(old), int(new)].append(key)
    summarize(data, gold)
    check(len(diff) == 6 and all(len(v) == 4 for v in diff.values()), "group")
    rng = random.Random(3600)
    means = [mean(v) for v in diff.values()]
    boot = sorted(mean(rng.choices(means, k=6)) for _ in range(10000))
    print(
        "old/new",
        dict(cells),
        "page deltas",
        dict(diff),
        "paired",
        round(mean(means), 4),
        "interval",
        boot[249],
        boot[9749],
        "retrieval gate",
        "PASS" if gate(cells) else "HOLD",
    )
    summary = defaultdict(Counter)
    schedule = jobs(corpus, data) + jobs(corpus, data, ("hardHead",))
    answers = rows("answers36") + rows("explore36")
    for task, x in zip(schedule, answers, strict=True):
        check(all(x[k] == task[k] for k in ("ids", "key", "arm")), "order")
        result, lines = render(x["text"], x["ids"], corpus)
        check(lines == x["lines"] and result == x["result"], "render")
        truth = set(gold[x["key"]])
        correct = result == "ANSWER" and set(json.loads(x["text"])) == truth
        s = summary[x["arm"]]
        s[result] += 1
        s["exact"] += correct
        s["wrongAnswer"] += result == "ANSWER" and not correct
        s["tokens"] += x["usage"]["total_tokens"]
        s["missedDespiteRecall"] += not correct and truth <= set(x["ids"])
    for k, v in summary.items():
        print(k, v)
    for arm in summary:
        times = sorted(x["ms"] for x in answers if x["arm"] == arm)
        print(arm, median(times), times[22])
    return gate(cells)


STAGES = {
    "36": review36,
    "35": review35,
    "34": review34,
    "33": review33,
    "32": review32,
    "30": review30,
    "31": review31,
}
if __name__ == "__main__":
    if sys.argv[1:] == ["--gate"]:
        sys.exit(0 if review36() else 1)
    for stage in sys.argv[1:] or sorted(STAGES):
        STAGES[stage]()
