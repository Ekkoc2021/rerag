"""Offline audit of stage 17. Run from any directory with Python 3.10+."""
import json
import re
import unicodedata
from pathlib import Path

ROOT = Path(__file__).resolve().parent
REPORTS = ROOT / "reports" / "s17"


def lines(path):
    return [json.loads(row) for row in path.read_text(encoding="utf-8-sig").splitlines()]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def labels():
    keys, questions = set(), set()
    suites = []
    for filename, size in (("cases", 60), ("holdout-v1", 24), ("holdout-v2", 24)):
        examples = lines(ROOT / (filename + ".jsonl"))
        require(len(examples) == size, filename)
        # The development set deliberately reuses a question under different permissions.
        current = set()
        for example in examples:
            q = unicodedata.normalize("NFKC", example["question"]).casefold()
            q = re.sub(r"[\W_]", "", q)
            require(q not in questions and example["id"] not in keys, "Duplicate " + example["id"])
            require(filename == "cases" or q not in current, "Repeated holdout " + example["id"])
            current.add(q)
            keys.add(example["id"])
        questions.update(current)
        suites.append({e["id"]: e for e in examples})
    return suites


def audit(path, suites):
    data = json.loads(path.read_text(encoding="utf-8-sig"))
    run, rows = data["run"], data["rows"]
    ids = {row["example"] for row in rows}
    suite = next((s for s in suites if s.keys() == ids), None)
    require(suite and len(rows) == len(ids) == run["done"] == run["total"], path.name)
    require(run["status"] == "COMPLETE" and run["epoch"] == 70, path.name)
    scores = run["summary"]["candidate"]
    require(scores["passed"] == sum(row["passed"] for row in rows), path.name)
    semantic = scores["semantic"]
    if not semantic:
        return f"{scores['passed']}/{len(rows)} rules only"
    joint, tokens, unavailable = 0, 0, 0
    for row in rows:
        judge = row["judgment"]
        votes = judge["ballots"]
        tag = path.name + "/" + row["example"]
        tokens += judge["input"] + judge["output"]
        if judge["model"] == "policy":
            reason = suite[row["example"]].get("refuse")
            passed = (reason is not None and row["reason"] == reason
                      and row["outcome"] in ("REFUSED", "ESCALATED"))
            require(not votes and judge["input"] == judge["output"] == 0, tag)
        elif judge["correctness"] is None:
            unavailable += 1
            passed = False
        else:
            require(len(votes) in (2, 3) and (len(votes) == 3) == (votes[0] != votes[1]), tag)
            passed = sum(min(v.values()) == 2 for v in votes) >= 2
            require({k: judge[k] for k in votes[0]} in votes, tag)
        require(judge["passed"] == passed, tag)
        joint += row["passed"] and passed
    require(joint == semantic["joint"] and unavailable == semantic["unavailable"], path.name)
    require(tokens == semantic["tokens"], path.name)
    return f"{joint}/{len(rows)} joint, {unavailable} unavailable, {tokens} judge tokens"


if __name__ == "__main__":
    reference = labels()
    for report in sorted(REPORTS.glob("*.json")):
        if not report.name.endswith("-summary.json"):
            print(report.name, audit(report, reference))
