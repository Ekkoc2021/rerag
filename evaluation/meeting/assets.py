"""Controlled asset revisions, adversarially similar names, wrong OCR and release checks."""

from lab import archive, binary, call, emit, need, stamp
from measure import replay
from scenario import DOCS, END, TASKS

PATH = "meeting/assets"


def asset(code, room, model, team, source):
    return {
        "code": code,
        "version": 1,
        "site": "青石园区",
        "room": room,
        "model": model,
        "team": team,
        "until": END,
        "expected": DOCS[source][1],
    }


CLOUD = asset("QS-YF-01", "云帆厅", "云鹤型", "青杉小组", "scan")
PINE = asset("QS-SY-01", "松影厅", "湖光投影仪", "石榴小组", "sheet")


def check(row, image, expected, log):
    body = {"code": row["code"], "version": row["version"], "image": binary(image)}
    status, result, ms = call(PATH + "/check", body)
    emit(
        log,
        code=row["code"],
        version=row["version"],
        image=image,
        status=status,
        check=result,
        ms=ms,
    )
    if (result.get("status") or status) != expected:
        raise AssertionError((status, result, expected))


def setup():
    with archive("s22-gate") as f:
        if need(PATH):
            raise ValueError("Expected an empty trial inventory")
        emit(
            f,
            before=stamp(),
            denied=call(PATH, CLOUD, "staff")[0],
            hidden=call(PATH, actor="operator")[0],
        )
        for row in [CLOUD, PINE]:
            need(PATH, row)
        check(CLOUD, "scan44.png", "READY", f)
        check(PINE, "sheet62.png", "HOLD", f)
        check(PINE, "sheet44.png", "READY", f)
        changed = {
            **PINE,
            "version": 2,
            "expected": PINE["expected"].replace("90 元", "99 元"),
        }
        need(PATH, changed)
        check(PINE, "sheet44.png", 409, f)
        check(changed, "sheet44.png", "HOLD", f)
        fixed = {**PINE, "version": 3}
        need(PATH, fixed)
        check(fixed, "sheet44.png", "READY", f)
        emit(
            f,
            after=stamp(),
            history=need(PATH + "?history=true", actor="staff", port=18082),
        )


if __name__ == "__main__":
    setup()
    replay("s22-regression", TASKS, ["GRAPH"])
