"""Controlled factors through the protected, uncached Java trial endpoint."""

import argparse

from lab import call
from measure import in_scope, replay, score
from scenario import TASKS

ARMS = ["A", "B", "C", "D"]


def trial(pair, port=18080):
    task, variant = pair
    code, packet, ms = call(
        "meeting/trials/" + variant, task.request(), task.actor, port=port
    )
    result = packet.get("response", {})
    candidates = [v.split(":")[0] for v in packet.get("candidates", [])]
    if any(not in_scope(task, doc) for doc in candidates):
        raise ValueError("Unexpected document")
    return {
        "id": task.id,
        "actor": task.actor,
        "variant": variant,
        "effective": packet.get("arm"),
        "status": code,
        "ms": ms,
        "candidates": candidates,
        "eligible": [v.split(":")[0] for v in packet.get("eligible", [])],
        "verification": packet.get("verification"),
        "calls": packet.get("calls", 0),
        "tokens": packet.get("tokens"),
        "degraded": result.get("degraded", False) or packet.get("fallback", False),
        **score(task, result),
    }


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("prefix")
    args = p.parse_args()
    for i in range(2):
        replay(f"{args.prefix}-{i + 1}", TASKS, ARMS, trial, reverse=i == 1)
    replay(args.prefix + "-extra", TASKS, ["RANK_ONLY", "RETRY", "ROUTED"], trial)
    replay(
        args.prefix + "-global",
        [t for t in TASKS if t.id in ("G06", "C01")],
        ["GLOBAL", "B", "D"],
        trial,
    )
