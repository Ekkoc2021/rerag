"""Build the standalone learning view from checked, synthetic reports only."""

import json

from report import load
from report24 import ROOT, verify

RUNS = [
    ("s20/s20-baseline", "01　最初基线 · v28"),
    ("s20/s20-after", "02　补充人数校验 · v29"),
    ("s21/s21-1", "03　同题对照 · 第一轮"),
    ("s21/s21-2", "04　同题对照 · 第二轮"),
    ("s21/s21-extra", "05　去提示、重写、自动选路"),
    ("s24/s24-dev", "06　开发集 · 180 题"),
    ("s24/s24-reg", "07　固定回归 · 60 题"),
    ("s24/s24-hold", "08　内部保留 · 60 题"),
]


def build():
    list(verify())
    payload = []
    questions = {
        q["id"]: q["question"]
        for q in map(
            json.loads, (ROOT / "suite.jsonl").read_text("utf8").splitlines()[1:]
        )
    }
    for path, title in RUNS:
        tasks = {}
        for row in load(ROOT / "reports" / (path + ".jsonl")):
            item = tasks.setdefault(
                row["id"],
                {
                    "id": row["id"],
                    "actor": row["actor"],
                    "q": questions[row["id"]],
                    "arms": [],
                },
            )
            item["arms"].append(
                [
                    row[k]
                    for k in (
                        "variant",
                        "correct",
                        "answer",
                        "reason",
                        "ms",
                        "docs",
                        "refsMissing",
                    )
                ]
                + [row.get("verification"), row.get("tokens")]
            )
        payload.append(
            {
                "title": title,
                "source": "../" + path + ".jsonl",
                "tasks": sorted(tasks.values(), key=lambda x: x["id"]),
            }
        )
    template = (ROOT / "reader.html").read_text("utf8")
    marker = "/*DATA*/ []"
    if template.count(marker) != 1:
        raise ValueError("Report template has no unique placeholder")
    return template.replace(
        marker,
        json.dumps(payload, ensure_ascii=False, separators=(",", ":")).replace(
            "<", "\\u003c"
        ),
    )


if __name__ == "__main__":
    out = ROOT / "reports" / "s25"
    out.mkdir(exist_ok=True)
    (out / "index.html").write_text(build(), encoding="utf8", newline="\n")
