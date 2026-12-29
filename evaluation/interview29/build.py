"""Rebuild the standalone question cards and check all 29th-stage links."""

import json
import re
import sys
from html import escape
from pathlib import Path
from statistics import median

HERE = Path(__file__).resolve().parent
COURSE = HERE.parents[1] / "docs/interview29"
sys.path.insert(0, str(HERE.parent / "telecom"))
from verify import cases, check, documents, score


def replay():
    rows = [
        json.loads(line)
        for line in (HERE / "reports/replay29.jsonl").read_text("utf8").splitlines()
    ]
    check(rows[0] == rows[-1], "snapshot")
    tasks = {t["id"]: t for t in cases()}
    seen = set()
    for r in rows[1:-1]:
        check(not r["cached"] and score(r, tasks[r["id"]], documents()), r["id"])
        seen.add(r["id"])
    check(
        len(rows) == 11
        and seen == {"B01", "B02", "B04", "B05", "B06", "N01", "N02", "N07", "H19"},
        "sample",
    )
    print(rows[0], len(seen), "passed", median(x["ms"] for x in rows[1:-1]), "ms")


def inline(raw):
    return re.sub(r"\[([^\]]+)\]\(([^)]+)\)", r'<a href="\2">\1</a>', escape(raw))


def build():
    cards = []
    codes = []
    mapping = (COURSE.parent / "field/coverage.md").read_text("utf8")
    related = re.findall(
        r"^\|([JAD]\d\d)\|([^|]+)\|\[(Q\d{3})\]", mapping, re.MULTILINE
    )
    expected = [
        f"{source}{i:02}"
        for source, count in (("J", 58), ("A", 22), ("D", 35))
        for i in range(1, count + 1)
    ]
    check([n for n, _, _ in related] == expected, "115 topic references")
    for n in range(1, 7):
        chapter = (COURSE / f"{n}.md").read_text("utf8")
        for group in chapter.split("\n## ")[1:]:
            intro, *items = group.strip().split("\n### ")
            label, links, proof = intro.strip().split("\n\n")
            check(len(items) == 6, label)
            data = [
                f"<header>{escape(label)}</header><p>{inline(links)}</p><small>{escape(proof[2:])}</small>"
            ]
            for item in items:
                title, *lines = item.strip().split("\n\n")
                codes.append(title.split("　")[0])
                code = codes[-1]
                data.append(f'<details id="{code}"><summary>{escape(title)}</summary>')
                refs = [n + " " + t for n, t, q in related if q == code]
                if refs:
                    data.append(
                        "<small>关联考点　" + escape("　·　".join(refs)) + "</small>"
                    )
                for line in lines:
                    if line.startswith("**"):
                        _, ask, answer = line.split("**")
                        data.append(
                            f"<details><summary>{escape(ask)}</summary><p>{escape(answer)}</p></details>"
                        )
                    else:
                        data.append("<p>" + escape(line) + "</p>")
                data.append("</details>")
            cards.append(
                '<section data-id="' + label[:2] + '">' + "".join(data) + "</section>"
            )
    for prefix, total in (("Q", 150), ("F", 30)):
        check(
            [int(c[1:]) for c in codes if c.startswith(prefix)]
            == list(range(1, total + 1)),
            prefix,
        )
    check(all(q in codes for _, _, q in related), "topic code")
    check(
        len(cards) == 30 and sum(x.count("<details") for x in cards) == 420, "prompts"
    )
    for key, count, page in (("E", 20, "experiments"), ("S", 10, "design")):
        numbers = re.findall(
            r"^## " + key + r"(\d+)",
            (COURSE / (page + ".md")).read_text("utf8"),
            re.MULTILINE,
        )
        check(list(map(int, numbers)) == list(range(1, count + 1)), page)
    for file in COURSE.glob("*.md"):
        for link in re.findall(r"\]\(([^)]+)\)", file.read_text("utf8")):
            path, _, anchor = link.partition("#")
            target = file.parent / path
            if path != "index.html":
                check(target.exists(), path)
            if anchor.startswith("L"):
                check(
                    target.read_text("utf8").splitlines()[int(anchor[1:]) - 1].strip(),
                    anchor,
                )
    text = (
        (HERE / "template.html")
        .read_text("utf8")
        .replace("<!-- CONTENT -->", "\n".join(cards))
    )
    if "--check" in sys.argv:
        check((COURSE / "index.html").read_text("utf8") == text, "stale HTML")
    else:
        (COURSE / "index.html").write_text(text, "utf8", newline="\n")
    print(
        "PASS 150 core + 150 follow-ups + 30 incidents x 3 probes, 20 experiments, 10 designs"
    )


if __name__ == "__main__":
    replay()
    build()
