"""Recompute a release decision from per-query records and local, trace-bound reviews."""

import argparse
import json
import math
from pathlib import Path

from evaluate import summarize


def records(path):
    rows = [json.loads(s) for s in path.read_text("utf8").splitlines()]
    if not rows or len({r["id"] for r in rows}) != len(rows):
        raise ValueError("missing rows or duplicate ids")
    return {r["id"]: r for r in rows}


def assess(answers, ranking, review, sections):
    if set(answers) != set(ranking):
        raise ValueError("rank and answer cohorts differ")
    for rows, mode in ((answers, "answers"), (ranking, "rank")):
        seen = set()
        for key, row in rows.items():
            if row["mode"] != mode or key != row["id"]:
                raise ValueError("wrong report type or id")
            if "error" not in row:
                if not row.get("run") or row["run"] in seen:
                    raise ValueError("missing or duplicated trace")
                seen.add(row["run"])
    if len({r["fingerprint"] for r in sections.values()}) != len(sections):
        raise ValueError("duplicate section question")
    for k, row in answers.items():
        if "error" in row:
            continue
        if k.startswith("N"):
            if row.get("refusalMatch") and row.get("outcome") != "REFUSED":
                raise ValueError("invalid refusal")
        elif row.get("answered") is not (row.get("outcome") == "ANSWER_READY"):
            raise ValueError("inconsistent answer status")
    scored = {r["id"]: r for r in review["rows"]}
    ready = {k: v for k, v in answers.items() if v.get("answered") and not k.startswith("N")}
    if len(scored) != len(review["rows"]) or ready.keys() != scored.keys():
        raise ValueError("provide one review for each answered positive")
    for k, r in scored.items():
        if r["trace"] != ready[k]["run"]:
            raise ValueError("review belongs to a different run")
        if (
            type(r["complete"]) is not bool
            or type(r["claims"]) is not int
            or type(r["supported"]) is not int
            or r["claims"] < 1
            or not 0 <= r["supported"] <= r["claims"]
        ):
            raise ValueError("invalid evidence review")
    a = summarize(list(answers.values()))
    r = summarize(list(ranking.values()))
    if not a["answerable"] or not sections:
        raise ValueError("empty positive or section sample")
    claims = sum(x["claims"] for x in scored.values())
    support = sum(x["supported"] for x in scored.values())
    complete = sum(x["complete"] for x in scored.values())
    sec = sum(1 <= x.get("ranked", 0) <= 5 for x in sections.values())
    stats = {
        "answers": a,
        "retrieval": r,
        "reviewMethod": review["method"],
        "claims": claims,
        "supported": support,
        "complete": complete,
        "reviewFaithfulness": round(support / claims, 4) if claims else None,
        "reviewCompleteGivenAnswer": round(complete / len(scored), 4) if scored else None,
        "reviewCompleteAmongAnswerable": round(complete / a["answerable"], 4),
        "sectionN": len(sections),
        "sectionHits": sec,
        "sectionHit5": round(sec / len(sections), 4),
    }
    blockers = []

    def need(ok, message):
        if not ok:
            blockers.append(message)

    need(a["n"] >= 60 and a["negatives"] >= 8, "insufficient_regression_set")
    need(
        a["errors"] + r["errors"] == 0 and not any("error" in x for x in sections.values()),
        "request_failures",
    )
    need(a["degraded"] == 0 and a["cached"] == 0, "cached_or_degraded")
    need(a["refusalMatches"] == a["negatives"], "negative_miss")
    need(
        r["denseOK"] == r["n"]
        and all(x.get("rerank") in ("OK", "EMPTY") for x in ranking.values()),
        "retrieval_fallback",
    )
    hits = sum(
        x.get("ranked", {}).get("rr", 0) > 0 for k, x in ranking.items() if not k.startswith("N")
    )
    need(hits >= math.ceil(0.8 * a["answerable"]), "hit5_below_80pct")
    need(complete >= math.ceil(0.8 * a["answerable"]), "complete_below_80pct")
    need(claims > 0 and support >= math.ceil(0.85 * claims), "support_below_85pct")
    need(
        len(sections) >= 300 and sec >= math.ceil(0.8 * len(sections)),
        "section_stress_below_target",
    )
    need(
        review.get("independent") is True and bool(review.get("reviewer")),
        "independent_review_pending",
    )
    need(a["n"] >= 300 and review.get("cohort") == "held-out-business", "business_holdout_pending")
    return dict(stats, blockers=blockers, decision="HOLD" if blockers else "QUALITY_CHECK_PASSED")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("answers", "rank", "review", "sections"):
        parser.add_argument(key, type=Path)
    parser.add_argument("--output", type=Path)
    opt = parser.parse_args()
    result = assess(
        records(opt.answers),
        records(opt.rank),
        json.loads(opt.review.read_text("utf8")),
        records(opt.sections),
    )
    out = json.dumps(result, ensure_ascii=False, indent=2)
    if opt.output:
        with opt.output.open("x", encoding="utf8") as fp:
            fp.write(out + "\n")
    print(out)
    raise SystemExit(0 if not result["blockers"] else 2)
