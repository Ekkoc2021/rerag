"""Check actual model metrics, authorization and the cache/worker dashboard on loopback."""

import argparse
import json
import os
from urllib import request

from lab import BASE, LAB, OPENER, Failure, api, cases, query


def check():
    try:
        api("/platform/status", "learner")
    except Failure as error:
        if not str(error).startswith("403"):
            raise
    else:
        raise RuntimeError("unexpected learner access")
    steps = {}
    user, payload = query(cases(["B04"])[0])
    for expansion in ("REWRITE", "AUTO"):
        info = {}
        response = api(
            "/answers",
            user,
            payload,
            options={"Strategy": "ADVANCED", "Expansion": expansion},
            info=info,
        )
        steps[expansion] = {
            "run": response["traceId"],
            "steps": info["steps"],
            "outcome": response["outcome"],
            "cached": response["cached"],
        }
    status = api("/platform/status", "curator")
    req = request.Request(
        BASE.removesuffix("/api/v1") + "/actuator/prometheus",
        headers={
            "X-User-Id": "curator",
            "Authorization": "Bearer " + os.environ["RERAG_TOKEN_CURATOR"],
        },
    )
    with OPENER.open(req, timeout=12) as response:
        found = any(line.startswith(b"rerag_chat_calls_total{") for line in response)
    if not found or not status["usage"] or not any(i["calls"] for i in status["usage"]):
        raise RuntimeError("chat metrics unavailable")
    report = {"prometheus": found, "learnerDenied": True, "expansion": steps}
    for key in (
        "deployment",
        "epoch",
        "cache",
        "traffic",
        "usage",
        "jobs",
        "alerts",
        "vectors",
        "policies",
    ):
        report[key] = status[key]
    if not any(row["epoch"] == status["epoch"] and row["total"] > 0 for row in status["vectors"]):
        raise RuntimeError("vector projection missing or stale")
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--name", required=True)
    args = parser.parse_args()
    if not args.name.replace("-", "").isalnum():
        parser.error("invalid name")
    result = check()
    with (LAB / "reports" / (args.name + ".json")).open("x", encoding="utf8") as fp:
        json.dump(result, fp, ensure_ascii=False, indent=2)
        fp.write("\n")
    print({k: v for k, v in result.items() if k not in {"policies", "usage"}})
