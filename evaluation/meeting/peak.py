"""Frozen stage-26 protocol. Keep concurrency, arrivals, inputs and labels from the first peak."""

import argparse
import time
from dataclasses import replace
from datetime import datetime, timedelta
from itertools import count
from threading import Lock

from lab import archive, emit, stamp
from measure import query
from pressure import pressure
from quality_run import run
from scenario import END, TASKS
from suite import SITES, site_tasks
from trials import trial

IDS = ["G01", "G02", "G03", "G04", "G05", "G06"]


def formal_worker():
    # Separate cache identity per actual arrival, all within the same validity interval.
    sequence = count()
    lock = Lock()
    base = datetime.fromisoformat("2033-03-01T02:00:00+00:00")

    def send(task, slot):
        with lock:
            instant = (base + timedelta(seconds=next(sequence))).isoformat()
        return {**query((replace(task, at=instant), "GRAPH")), "asOf": instant}

    return send


def run_peaks(prefix, arm):
    for i in (1, 2):
        pressure(
            f"hops-{i}",
            54,
            0.5,
            IDS,
            worker=lambda t, slot: trial((t, arm)),
            prefix=prefix,
        )
        print("round", i, flush=True)


def checks(prefix):
    with archive(prefix + "scope") as f:
        emit(f, snapshot=stamp())
        for i in range(1, 10):
            for task in site_tasks(i)[0]:
                if task.id.startswith("G"):
                    # Keep the original questions intact, including explicit location prefixes.
                    emit(f, case="original", **trial((task, "VERIFIED")))
            # Also ask from within the already selected site. No labels enter inference.
            site = SITES[i - 1]
            local = [
                f"{site.main}厅的投影仪对应哪个型号？",
                f"{site.main}厅投影仪的维护团队是哪个？",
                f"{site.device}投影仪的维护团队驻地在哪里？",
                f"{site.family}型的维护小组叫什么，驻地在哪里？",
            ]
            cases = [t for t in site_tasks(i)[0] if t.id.startswith("G")][:4]
            for task, question in zip(cases, local, strict=True):
                emit(
                    f,
                    case="selected-site",
                    question=question,
                    **trial((replace(task, question=question), "VERIFIED")),
                )
        g = next(t for t in TASKS if t.id == "G01")
        for label, t in [
            ("expired", replace(g, at=END)),
            ("denied", replace(g, actor="operator")),
            (
                "no-such-device",
                replace(g, question="银蝶堂的投影仪由哪个维护团队负责？"),
            ),
            ("unrelated", next(t for t in TASKS if t.id == "O01")),
        ]:
            row = trial(
                (
                    replace(t, words="", sources="", action="REFUSE")
                    if label != "unrelated"
                    else t,
                    "VERIFIED",
                )
            )
            emit(f, case=label, **row)
        emit(f, snapshot=stamp())


def main(prefix, arm, mode):
    if mode == "peaks":
        run_peaks(prefix, arm)
    elif mode == "formal":
        pressure("formal", 54, 0.5, IDS, worker=formal_worker(), prefix=prefix)
    elif mode == "judge":
        run("meeting20", prefix)
    elif mode == "soak":
        pressure(
            "soak", 360, 0.5, IDS, worker=lambda t, slot: trial((t, arm)), prefix=prefix
        )
    elif mode == "scope":
        checks(prefix)
    elif mode == "compare":
        run_peaks(prefix, arm)
        # Leave room for other calls on this account in the fixed rate-limit window.
        time.sleep(6)
        pressure("formal", 54, 0.5, IDS, worker=formal_worker(), prefix=prefix)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument(
        "label",
        choices=[
            "before",
            "after",
            "control",
            "repeat",
            "pilot",
            "final",
            "release",
            "confirm",
        ],
    )
    p.add_argument(
        "mode", choices=["peaks", "formal", "judge", "scope", "soak", "compare"]
    )
    args = p.parse_args()
    main(
        "s26-" + args.label + "-",
        "D" if args.label in ("before", "control") else "VERIFIED",
        args.mode,
    )
