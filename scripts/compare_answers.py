"""Compare two answer runs over the same labeled questions. Never contact external services."""

import argparse
import json
from collections import Counter
from pathlib import Path

from lab import LAB, cases


def load(path, mode, expected):
    records = {}
    for line in path.read_text("utf-8-sig").splitlines():
        row = json.loads(line)
        key = row["id"]
        if key in records or row["mode"] != mode or "error" in row:
            raise ValueError(f"Invalid {mode} row: {key}")
        records[key] = row
    if expected != set(records):
        raise ValueError(f"Inconsistent case set for {mode}")
    return records


def compare(previous, current, rank):
    labels = cases([])
    positive = {item["id"] for item in labels if "evidence" in item}
    negative = {item["id"] for item in labels if "refuse" in item}
    if positive & negative or len(positive | negative) != len(labels):
        raise ValueError("Each case needs one unique label")
    old = load(previous, "answers", positive | negative)
    new = load(current, "answers", positive | negative)
    ranking = load(rank, "rank", positive | negative)
    cohort = {i for i in positive if ranking[i]["ranked"]["all"] and not old[i]["answered"]}
    multi = {i for i in positive if i.startswith("M")}

    def stats(rows, subset):
        answered = sorted(i for i in subset if rows[i]["answered"])
        covered = sorted(i for i in answered if rows[i]["citations"]["all"])
        return {
            "n": len(subset),
            "answered": len(answered),
            "fullAt5": len(covered),
            "answeredIds": answered,
            "missingAnchor": sorted(set(answered) - set(covered)),
            "refusals": dict(
                Counter(rows[i]["reason"] for i in sorted(subset) if not rows[i]["answered"])
            ),
        }

    result = {
        name: {"old": stats(old, ids), "new": stats(new, ids)}
        for name, ids in (
            ("positive", positive),
            ("missedAfterRank", cohort),
            ("sameSpaceMulti", multi),
        )
    }
    result.update(
        cohort=sorted(cohort),
        newlyAnswered=sorted(i for i in positive if new[i]["answered"] and not old[i]["answered"]),
        lost=sorted(i for i in positive if old[i]["answered"] and not new[i]["answered"]),
        negativeCount=len(negative),
        previousNegativeErrors=sorted(i for i in negative if not old[i]["refusalMatch"]),
        negativeErrors=sorted(i for i in negative if not new[i]["refusalMatch"]),
    )
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    folder = LAB / "reports"
    parser.add_argument("current", type=Path)
    parser.add_argument("--previous", type=Path, default=folder / "final-answers.jsonl")
    parser.add_argument("--rank", type=Path, default=folder / "candidates30.jsonl")
    args = parser.parse_args()
    print(json.dumps(compare(args.previous, args.current, args.rank), indent=2))
