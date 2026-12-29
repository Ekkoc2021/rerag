"""Replay the archived teaching evidence offline. A valid archive is not launch approval."""

from brief import build
from report import load, read
from report24 import ROOT, data, outcome

REPORTS = ROOT / "reports"


def check_journey():
    before, after = (
        load(REPORTS / "s20" / f"s20-{key}.jsonl") for key in ("baseline", "after")
    )
    assert {(r["id"], r["variant"]) for r in before} == {
        (r["id"], r["variant"]) for r in after
    }
    assert len(before) == 60
    for key in ("1", "2", "extra", "global"):
        rows = load(REPORTS / "s21" / f"s21-{key}.jsonl")
        assert len(rows) == {"1": 120, "2": 120, "extra": 90, "global": 6}[key]
    gate = read(REPORTS / "s22" / "s22-gate.jsonl")
    assert gate[0]["hidden"] == gate[0]["denied"] == 403
    assert {
        r["check"]["issue"] for r in gate[1:-1] if r["check"].get("status") == "HOLD"
    } == {"MODEL_MISMATCH", "FIELD_MISMATCH"}
    assert len(load(REPORTS / "s22" / "s22-regression.jsonl")) == 30
    orders = read(REPORTS / "s23" / "s23-orders.jsonl")
    for row in orders:
        if row.get("event") == "concurrent drafts":
            assert len(row["results"]) == 2 and row["results"][0] == row["results"][1]
        if "retry" in row:
            assert row["current"] == [row["retry"]]
    accepted = [r["receipt"] for r in orders if r.get("receipt")]
    assert len({r["id"] for r in accepted}) == 1
    assert [r["revision"] for r in accepted] == list(range(2, 9))
    assert accepted[-1]["state"] == "REVIEWED"
    assert orders[-1]["operator"] == 404 and orders[-1]["staff"] == 200
    assert read(REPORTS / "s23" / "chrome.json")[0]["failed"] == []


def check_scale():
    summary = outcome()
    assert sum(r["n"] for r in summary["all"].values()) == 900
    assert not summary["pressure"]["hops"]["plannedPass"]
    assert summary["pressure"]["steady"]["plannedPass"]
    assert any(r.get("write", {}).get("chunkCount") for r in data("steady"))
    for mode in ("deadline", "normal"):
        rows = [r for r in data("deadline") if r.get("mode") == mode]
        assert len(rows) == 3 and all(
            r["degraded"] == (mode == "deadline") and r["correct"] for r in rows
        )
    assert data("judge-meeting20")[-1]["run"]["summary"]["blockers"]
    assert summary["needsReview"]
    assert (REPORTS / "s25" / "index.html").read_text("utf8") == build()


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Verification needs enabled assertions")
    check_journey()
    check_scale()
    print(
        "Stages 20-25 verified. See report26.py for follow-up peak-load and citation checks."
    )
