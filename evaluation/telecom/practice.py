"""Render offline interview drills from verified synthetic requests only."""

import json

from cases import HERE, cases
from verify import ROOT, diagnostic, monitoring, run


def page():
    payload = {
        "cases": cases(),
        "packs": [run(ROOT), run(ROOT / "patched")],
        "health": monitoring(),
        "repeat": diagnostic(),
    }
    raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).replace(
        "<", "\\u003c"
    )
    template = (HERE / "practice.html").read_text("utf8")
    token = "/*ARCHIVE*/ {}"
    if template.count(token) != 1:
        raise ValueError("Missing placeholder")
    return template.replace(token, raw)


if __name__ == "__main__":
    (ROOT / "index.html").write_text(page(), encoding="utf8", newline="\n")
