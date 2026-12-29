"""Build a local, dependency-free timeline. Only synthetic questions and checked fields are included."""

import json
from pathlib import Path

from report import read
from report26 import DIRECTORY, ROOT, TASK, missed, quality, stats


def timeline(file, title):
    raw = read(file)
    score = stats(raw)
    by_slot = {r["slot"]: r for r in raw if "slot" in r}
    blockers = {i: [indices, delay] for i, _, indices, delay in missed(raw)}
    events = []
    for i in range(score["planned"]):
        row = by_slot[i]
        task = TASK[raw[0]["ids"][i % len(raw[0]["ids"])]]
        events.append(
            {
                "id": task.id,
                "question": task.question,
                "blocked": blockers.get(i),
                **{
                    k: row.get(k)
                    for k in (
                        "answer",
                        "reason",
                        "docs",
                        "correct",
                        "ms",
                        "cached",
                        "skipped",
                        "effective",
                        "calls",
                    )
                },
            }
        )
    return {
        "name": title,
        "summary": score,
        "file": ("../" + file.parent.name + "/" + file.name),
        "events": events,
    }


def view():
    selected = [
        (ROOT / "s24" / "s24-hops.jsonl", "第 24 阶段 · 原始高峰"),
        (DIRECTORY / "s26-before-hops-1.jsonl", "v32 · 同快照基线 1"),
        (DIRECTORY / "s26-before-hops-2.jsonl", "v32 · 同快照基线 2"),
        (DIRECTORY / "s26-pilot-hops-1.jsonl", "v33 · 首版 1"),
        (DIRECTORY / "s26-pilot-hops-2.jsonl", "v33 · 首版 2"),
        (DIRECTORY / "s26-final-hops-1.jsonl", "v34 · 复测 1"),
        (DIRECTORY / "s26-final-hops-2.jsonl", "v34 · 复测 2"),
        (DIRECTORY / "s26-before-formal.jsonl", "v32 · 正式问答"),
        (DIRECTORY / "s26-final-formal.jsonl", "v34 · 正式问答"),
        (DIRECTORY / "s26-release-hops-1.jsonl", "v35 · 发布复测 1"),
        (DIRECTORY / "s26-release-hops-2.jsonl", "v35 · 发布复测 2"),
        (DIRECTORY / "s26-release-formal.jsonl", "v35 · 正式问答"),
        (DIRECTORY / "s26-control-hops-1.jsonl", "v35 · D 对照 1"),
        (DIRECTORY / "s26-control-hops-2.jsonl", "v35 · D 对照 2"),
    ]
    charts = [timeline(p, t) for p, t in selected]
    reviews = []
    for label in ["before", "after", "final", "repeat", "release", "confirm"]:
        file = DIRECTORY / ("s26-" + label + "-judge-meeting20.jsonl")
        report = read(file)
        evidence = []
        for r in report[-1]["results"]:
            if r["example"] in ("C01", "C06", "G01", "G02"):
                evidence.append(
                    {
                        "id": r["example"],
                        "reason": r["reason"],
                        "answer": r["answer"],
                        "citations": [c["id"].split(":")[0] for c in r["citations"]],
                        "missing": r["missing"],
                        "judgment": r["judgment"]["code"],
                    }
                )
        reviews.append(
            {"file": file.name, "summary": quality(report), "evidence": evidence}
        )
    data = json.dumps(
        {"charts": charts, "reviews": reviews},
        ensure_ascii=False,
        separators=(",", ":"),
    ).replace("<", "\\u003c")
    template = Path(__file__).with_name("peak.html").read_text("utf8")
    token = "/*ARCHIVE*/ {}"
    if template.count(token) != 1:
        raise ValueError("Invalid page template")
    return template.replace(token, data)


if __name__ == "__main__":
    (DIRECTORY / "index.html").write_text(view(), encoding="utf8", newline="\n")
