"""Offline replay of the archived stage 19 experiments. No network or model credentials."""

import json
import statistics
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / "evaluation/lab/reports/s19"


def load(name):
    path = ROOT / (name + ".jsonl")
    return [json.loads(line) for line in path.read_text("utf-8-sig").splitlines()]


def parser():
    old = {r["name"]: r for r in load("parser-lab")}
    new = {r["name"]: r for r in load("parser-stage19")}
    assert len(old) == 7 and old.keys() == new.keys()
    for name, row in new.items():
        assert row["digest"] == old[name]["digest"]
        if "blank" in name:
            assert row["status"] == 400 and not row.get("chunks")
        else:
            assert row["status"] == 200
            last = row["chunks"][-1]
            if name == "native.pdf":
                assert row["chunks"] == old[name]["chunks"]
            else:
                assert "@ocr-" in last["anchor"]
                assert all(
                    word in last["text"] for word in ("ZX702", "45 天", "350 GEL")
                )
    assert new["mixed.pdf"]["chunks"][1]["anchor"].startswith("p2-")
    print(
        "Readable files processed before/after:",
        [sum(r["status"] == 200 for r in group.values()) for group in (old, new)],
    )


def boundaries():
    setup = load("setup-b")
    assert sum(r.get("status") == 201 for r in setup) == 9
    assert sum("build" in r and r["status"] == 200 for r in setup) == 8
    assert any(r.get("staleWrite") == 409 and r["deniedWrite"] == 403 for r in setup)
    assert sum(r.get("status") == 422 for r in setup) == 2
    _, primary, replica, blue, owner, learner, expired, global_view = load("explore-b")
    assert primary["paths"] == replica["paths"] and len(primary["paths"]) == 4
    assert primary["relations"] == replica["relations"] == 8
    assert not primary["internal"] and not replica["internal"] and owner["internal"]
    assert blue["status"] == 401 and learner["nodes"] == expired["nodes"] == 0
    assert len(global_view["topics"]) >= 2
    life = load("lifecycle")[1:]
    assert [r["stage"] for r in life] == [
        "built-v1",
        "stale-v1",
        "rebuilt-v2",
        "removed",
        "conflict",
        "conflict",
        "withdrawn",
    ]
    for row in life:
        if row["stage"] == "conflict":
            assert row["reason"] == "CONFLICT"
        else:
            assert row["expected"] == row["objects"]
    print("Projection, isolation, lifecycle and conflict checks passed")


def comparison(name):
    meta, *rows = load(name)
    print(name, meta["pipeline"], meta["at"], "epoch", meta["epoch"])
    for stage in ("ranked", "graph"):
        ranked = [r for r in rows if r.get("stage") == stage and r["targets"]]
        assert len(ranked) == 5
        assert all(r["full"] == set(r["targets"]).issubset(r["top"]) for r in ranked)
        print(" ", stage, "top5", sum(r["full"] for r in ranked), "/5")
    for group in ("ELASTICSEARCH", "GRAPH"):
        runs = [r for r in rows if r.get("backend", "").startswith(group)]
        assert {r["case"] for r in runs} == {
            "local",
            "multi",
            "ocr",
            "auto",
            "global",
            "hidden",
        }
        assert len(runs) == 6 and all(r["status"] == 200 for r in runs)
        assert all("private" not in doc for r in runs for doc in r["docs"])
        hidden = next(r for r in runs if r["case"] == "hidden")
        assert not hidden["docs"] and hidden["result"] == "REFUSED"
        failures = [
            r["case"] + "/" + (r["reason"] or "terms or citations")
            for r in runs
            if not r["terms"] or (r["case"] != "hidden" and not r["full"])
        ]
        print(
            " ",
            group,
            "terms",
            sum(r["terms"] for r in runs),
            "full",
            sum(r["full"] for r in runs),
            "median(ms)",
            round(statistics.median(r["ms"] for r in runs), 1),
            "cached",
            sum(r["cached"] for r in runs),
            "failures",
            failures,
        )


def final_checks():
    original = load("photo")
    corrected = load("photo-v2")
    assert original[-1]["refusal"] == "NO_EVIDENCE"
    assert original[1]["preview"][0][0] == corrected[1]["preview"][0][0]
    assert "海菜" in original[1]["preview"][0][1]
    assert corrected[1]["preview"][0][1].count("海棠打印机") == 2
    assert (
        "文印中心" in corrected[-1]["answer"] and "@ocr-" in corrected[-1]["anchors"][0]
    )
    assert load("scan")[-1]["status"] == 422
    assert len([row for row in corrected if "fact" in row]) == 2
    rows = [row for run in "def" for row in load("compare-" + run) if "backend" in row]
    expected = {
        "local": ("松柏小组",),
        "multi": ("兰亭工坊",),
        "ocr": ("45 天", "350 GEL"),
        "auto": ("文印中心",),
        "global": ("星环投影机", "白帆音箱"),
    }
    for backend in ("ELASTICSEARCH", "GRAPH"):
        trials = [r for r in rows if r["backend"].startswith(backend)]
        assert len(trials) == 18 and all(
            not r["cached"] and not r["degraded"] for r in trials
        )
        for row in trials:
            case = row["case"]
            if case == "hidden":
                assert row["reason"] == "NO_EVIDENCE" and not row["answer"]
            if backend == "GRAPH" and case in expected:
                assert row["full"] and all(
                    term in row["answer"] for term in expected[case]
                )
                if case == "ocr":
                    assert row["ocr"]
        print(
            backend,
            "matches",
            sum(r["terms"] for r in trials),
            "/18",
            "complete sources",
            sum(r["full"] for r in trials),
            "/15",
            "median(ms)",
            round(statistics.median(r["ms"] for r in trials), 1),
        )


if __name__ == "__main__":
    parser()
    boundaries()
    for file in sorted(ROOT.glob("compare-*.jsonl")):
        comparison(file.stem)
    final_checks()
