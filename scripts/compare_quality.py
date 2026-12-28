"""Compare completed single-agent quality reports across pipeline releases, offline."""

import argparse
import json
import math
from pathlib import Path

LAB = Path(__file__).resolve().parents[1] / "evaluation" / "lab"
FIELDS = ("example", "outcome", "reason", "passed", "missing", "firstRank", "retrieved", "ms")


def compact(report):
    """Accept the admin export or the text-free form used in evaluation/lab/reports."""
    run = report.get("run", report)
    if run.get("status", "COMPLETE") != "COMPLETE" or run.get("baseline") or run["summary"]["baseline"]:
        raise ValueError("Expected a completed single-agent run")
    result = {key: run[key] for key in ("id", "created", "epoch", "pipeline", "candidate", "summary")}
    if "suite" in report:
        dataset = report["suite"]["dataset"]
        if run["dataset"] != dataset["id"]:
            raise ValueError("Report refers to another dataset")
        result.update(dataset=f"{dataset['key']}@{dataset['version']}", rules=dataset["rules"])
    else:
        result.update(dataset=report["dataset"], rules=report["rules"])
    result["results"] = [{field: row[field] for field in FIELDS} for row in report["results"]]
    return result


def validate(report, labels):
    rows = {row["example"]: row for row in report["results"]}
    if len(rows) != len(report["results"]) or rows.keys() != labels.keys():
        raise ValueError("Duplicate, missing or unknown case IDs")
    positive = [row for key, row in rows.items() if "evidence" in labels[key]]
    negative = [row for key, row in rows.items() if "refuse" in labels[key]]
    for row in positive:
        evidence = labels[row["example"]]["evidence"]
        if not (0 <= row["firstRank"] <= 5 and 0 <= row["retrieved"] <= len(evidence)
                and bool(row["retrieved"]) == bool(row["firstRank"])):
            raise ValueError("Invalid ranking")
        if row["passed"] and (row["missing"] or row["outcome"] != "ANSWER_READY"):
            raise ValueError("Positive passed without complete evidence")
    for row in negative:
        if row["passed"] and row["reason"] != labels[row["example"]]["refuse"]:
            raise ValueError("Wrong refusal reason")
    times = sorted(row["ms"] for row in rows.values())
    metrics = report["summary"]["candidate"]
    expected = {
        "count": len(rows), "positives": len(positive), "negatives": len(negative),
        "passed": sum(r["passed"] for r in rows.values()),
        "covered": sum(not r["missing"] for r in positive),
        "refused": sum(r["passed"] for r in negative),
        "hit": sum(bool(r["firstRank"]) for r in positive),
        "mrr": sum(1 / r["firstRank"] for r in positive if r["firstRank"]) / len(positive),
        "recall": sum(r["retrieved"] / len(labels[r["example"]]["evidence"]) for r in positive) / len(positive),
        "tokens": sum(u["input"] + u["output"] for u in metrics["usage"].values()),
        "p50": times[math.ceil(len(times) * .5) - 1], "p95": times[math.ceil(len(times) * .95) - 1],
    }
    for key, value in expected.items():
        if not math.isclose(metrics[key], value, abs_tol=1e-10):
            raise ValueError(f"Summary disagrees with case results: {key}")
    return rows


def compare(before, after, labels):
    for key in ("dataset", "rules", "epoch", "candidate"):
        if before[key] != after[key]:
            raise ValueError(f"Incomparable reports: {key}")
    if before["id"] == after["id"]:
        raise ValueError("Expected two distinct runs")
    old, new = validate(before, labels), validate(after, labels)
    return {
        "gains": [k for k in labels if not old[k]["passed"] and new[k]["passed"]],
        "regressions": [k for k in labels if old[k]["passed"] and not new[k]["passed"]],
        "remaining": [k for k in labels if not old[k]["passed"] and not new[k]["passed"]],
        "faster": sum(new[k]["ms"] < old[k]["ms"] for k in labels),
        "blockers": after["summary"]["blockers"],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--save-compact", type=Path, help="Write only the candidate summary and non-text fields")
    args = parser.parse_args()
    labels = [json.loads(line) for line in (LAB / "cases.jsonl").read_text("utf-8").splitlines() if line]
    before, after = [compact(json.loads(p.read_text("utf-8-sig"))) for p in (args.before, args.after)]
    delta = compare(before, after, {row["id"]: row for row in labels})
    if args.save_compact:
        with args.save_compact.open("x", encoding="utf-8") as out:
            json.dump(after, out, ensure_ascii=False, indent=2)
            out.write("\n")
    for report in (before, after):
        print(report["pipeline"], json.dumps(report["summary"]["candidate"], ensure_ascii=False))
    print(json.dumps(delta, ensure_ascii=False))
    if delta["blockers"] or len(delta["regressions"]) > after["rules"]["maxRegressions"]:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
