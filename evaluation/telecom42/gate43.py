"""Strict gate for the advance candidate HARD, committed threshold in phase 42."""
import json
import sys
from audit import read_lines, summarize, HERE


def full(row, arm):
    return set(row["gold"]) <= set(row["ranking"][arm])


def gate():
    rows = read_lines("s43-frozen.jsonl")
    frozen = json.loads((HERE / "frozen.json").read_text("utf8"))
    assert len(frozen) == len(rows) == 24
    for case, run in zip(frozen, rows):
        assert (case["key"], case["q"], case["gold"], case["scene"]) == (
            run["key"], run["question"], run["gold"], run["scene"])
    total = sum(full(row, "HARD") for row in rows)
    passed = total >= 23
    for scene in ("SHOP", "FIELD", "NETWORK"):
        group = [r for r in rows if r["scene"] == scene]
        assert len(group) == 8
        before, after = (sum(full(row, arm) for row in group) for arm in ("MMR", "HARD"))
        print(scene, before, "->", after)
        passed &= after >= before
    print("eligible for further trials" if passed else "HOLD")
    return passed


if __name__ == "__main__":
    summarize("s43-frozen.jsonl", 24)
    summarize("s43-regression.jsonl", 24)
    if not gate() and "--gate" in sys.argv:
        sys.exit(1)
