"""Offline only. Build a human review worksheet without contacting a model or copying course text."""

import csv
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / "evaluation" / "lab"
REPORTS = ROOT / "reports"


def records(name):
    return {r["id"]: r for r in map(json.loads, (REPORTS / name).read_text("utf8").splitlines())}


def main():
    answers = records("final-answers.jsonl")
    candidates = records("candidates30.jsonl")
    if len(answers) != 60 or answers.keys() != candidates.keys():
        raise ValueError("different case sets")
    fields = [
        "id",
        "traceId",
        "outcome",
        "refusalReason",
        "allEvidenceAt5",
        "allCitations",
        "requiresRefusal",
        "refusalMatched",
        "totalClaims",
        "supportedClaims",
        "allPartsAnswered",
        "reviewer",
        "reviewNotes",
    ]
    with (REPORTS / "review.csv").open("x", encoding="utf-8-sig", newline="") as file:
        writer = csv.writer(file, lineterminator="\n")
        writer.writerow(fields)
        for key, r in answers.items():
            writer.writerow(
                [
                    key,
                    r["run"],
                    r["outcome"],
                    r.get("reason"),
                    candidates[key]["ranked"].get("all"),
                    r["citations"].get("all"),
                    key.startswith("N"),
                    r.get("refusalMatch"),
                    None,
                    None,
                    None,
                    None,
                    None,
                ]
            )


if __name__ == "__main__":
    main()
