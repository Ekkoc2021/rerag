"""On-host HTTP driver, reusing the unchanged phase 51 scoring and phase 46 SSE checks."""
import hashlib
import json
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from run51 import publish, run, jobs as previous_jobs

ROOT = Path(__file__).parent


def load(name):
    manifest = json.loads((ROOT / "freeze52.json").read_text())
    raw = (ROOT / name).read_bytes()
    if hashlib.sha256(raw).hexdigest() != manifest[name]:
        raise ValueError("Unexpected frozen input")
    return [json.loads(line) for line in raw.splitlines()]


def controls():
    for name in ("blind51.jsonl", "confirm51.jsonl"):
        for line in (ROOT / name).read_text().splitlines():
            case = json.loads(line)
            if case["id"] not in {"B13", "B15", "T05", "T13", "B35", "T07"}:
                continue
            if case["id"] == "T13":
                # Separate diagnostic task. Do not mutate the original phase 51 benchmark.
                case.update(unsupported=True, expected=[])
            for stream in (False, True):
                yield case, "ADVANCED", stream
    yield from previous_jobs("control")


def blind():
    for case in load("blind52.jsonl"):
        for strategy in ("RERAG", "ADVANCED"):
            # Rotate by subject, not task, so both protocols get all task types.
            stream = (((int(case["id"][1:]) - 1) // 4 % 4) in (0, 3)) ^ (strategy == "ADVANCED")
            yield case, strategy, stream


if __name__ == "__main__":
    mode = sys.argv[1]
    if mode == "publish":
        inputs = load("docs52.jsonl")
    else:
        inputs = {"control": controls, "blind": blind}[mode]()
    with ThreadPoolExecutor(max_workers=1 if mode == "publish" else 3) as pool:
        for record in pool.map(publish if mode == "publish" else run, inputs):
            print(json.dumps(record, ensure_ascii=False), flush=True)
