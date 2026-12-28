"""Verify the frozen learning archive without accessing the lab or spending model tokens."""
import contextlib
import hashlib
import io
import json
import unicodedata
from pathlib import Path

from stability import report

ROOT = Path(__file__).resolve().parents[2] / "evaluation" / "lab"
ARCHIVE = ROOT / "reports" / "s16"


def load_jsonl(path):
    return [json.loads(line) for line in path.read_text(encoding="utf-8-sig").splitlines()]


def read(name):
    return json.loads((ARCHIVE / name).read_text(encoding="utf-8-sig"))


def validate_measurements():
    n = 0
    for expected in sorted(ARCHIVE.glob("*-summary.jsonl")):
        raw = expected.with_name(expected.name.replace("-summary", ""))
        output = io.StringIO()
        with raw.open(encoding="utf-8-sig") as stream, contextlib.redirect_stdout(output):
            report(stream)
        rows = [json.loads(line) for line in output.getvalue().splitlines()]
        assert rows == load_jsonl(expected), raw.name
        for sample in load_jsonl(raw):
            assert not {"question","answer","citations","headers","actor","token"}.intersection(sample)
        n += sum(row["n"] for row in rows)
    assert n == 405
    for record in read("fault-counters.json"):
        samples = load_jsonl(ARCHIVE / record["samples"])[1:]
        if record["pipeline"] == "lab-v22":
            assert len(samples) == 8 and all(x["ok"] and x["degraded"] and not x["cached"] for x in samples)
            assert [x["asOf"] for x in samples[:4]] == [x["asOf"] for x in samples[4:]]
            assert all(x["reason"] == "model_fallback" for x in samples)
        if record["samples"] == "unavailable.jsonl":
            assert all(x["http"] == 503 for x in samples)
    print("Recomputed", n, "samples, including warm-ups, controls and faults")


def validate_scores(name, dataset):
    data = read(name)
    score = data["run"]["summary"]["candidate"]
    rows = data["rows"]
    assert {r["example"] for r in rows} == {r["id"] for r in dataset}
    assert len(rows) == len(dataset) == score["count"]
    assert sum(r["passed"] for r in rows) == score["passed"]
    if score["semantic"]:
        stats = score["semantic"]
        assert stats["joint"] == sum(r["passed"] and r["judgment"]["passed"] for r in rows)
        assert stats["tokens"] == sum(r["judgment"]["input"] + r["judgment"]["output"] for r in rows)
    print(name, score["passed"], "/", len(rows), score["semantic"])


def normalize(row):
    return "".join(unicodedata.normalize("NFKC",row["question"]).lower().split())


def main():
    frozen = ROOT / "holdout-v1.jsonl"
    digest = hashlib.sha256(frozen.read_text(encoding="utf-8").strip().encode()).hexdigest()
    assert digest == "025f8ba79bdc5c1c5965e4bcf55bae2ea538ceeabee5691cafbafbb2caad416d"
    blind = load_jsonl(frozen)
    dev = load_jsonl(ROOT / "cases.jsonl")
    assert not set(map(normalize,blind)).intersection(map(normalize,dev))
    validate_scores("blind-first.json",blind)
    validate_scores("blind-replay.json",blind)
    validate_scores("development.json",dev)
    validate_measurements()
    monitor = read("monitor.json")
    assert monitor["duplicate"] == 409 and monitor["final"] == "OFF"
    assert [x["state"] for x in monitor["history"]] == ["ARMED","RUNNING","PASS","ALERT","PASS","OFF"]
    assert all(r["expected"] == r["passed"] for r in load_jsonl(ARCHIVE / "calibration.jsonl"))
    try:
        report(['{"mode":"fresh","n":1}'])
    except ValueError:
        pass
    else:
        raise AssertionError("Truncated files should fail validation")


if __name__ == "__main__":
    main()
