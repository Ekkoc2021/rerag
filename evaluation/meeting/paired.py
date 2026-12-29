"""Compare matched task outcomes. Isolation between arms is checked before summarizing."""

import sys
from collections import Counter
from pathlib import Path

from report import load, totals


def summarize(paths):
    repeated = [load(p) for p in paths]
    rows = [r for batch in repeated for r in batch]
    for name in sorted({r["variant"] for r in rows}):
        group = [r for r in rows if r["variant"] == name]
        print(
            name,
            totals(group),
            "missed",
            dict(Counter(r["id"] for r in group if not r["correct"])),
        )
    for left, right in (("A", "B"), ("A", "C"), ("C", "D"), ("B", "D")):
        changes = Counter()
        for batch in repeated:
            a = {r["id"]: r for r in batch if r["variant"] == left}
            b = {r["id"]: r for r in batch if r["variant"] == right}
            if not a or not b:
                continue
            if a.keys() != b.keys():
                raise ValueError("Unpaired tasks")
            for k, x in a.items():
                y = b[k]
                if x["correct"] != y["correct"]:
                    changes["gained" if y["correct"] else "lost"] += 1
                else:
                    changes["bothPass" if x["correct"] else "bothFail"] += 1
                if (
                    x["candidates"] == y["candidates"]
                    and x["eligible"] == y["eligible"]
                ):
                    changes["matched"] += 1
                    changes["matchedLeftPass"] += int(x["correct"])
                    changes["matchedRightPass"] += int(y["correct"])
                if x["candidates"] != y["candidates"]:
                    changes["differentCandidates"] += 1
                if x["eligible"] != y["eligible"]:
                    changes["differentEligible"] += 1
        print(left, right, dict(changes))


if __name__ == "__main__":
    summarize([Path(f) for f in sys.argv[1:]])
