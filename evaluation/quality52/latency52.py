"""Use the frozen 300-task driver unchanged. Also time callers across 429 backoff."""
import json
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import run46


class AttemptClock(threading.local):
    """run46.send uses sleep only for 429 responses. Keep each worker's waits separate."""
    monotonic = staticmethod(time.monotonic)

    def reset(self):
        self.waits = []

    def sleep(self, seconds):
        self.waits.append(seconds)
        time.sleep(seconds)


def timed(entry):
    start = time.monotonic()
    run46.time.reset()
    response = run46.test((entry, bool(int(entry["id"][1:]) % 2)))
    response.update(clientMs=round(1000 * (time.monotonic() - start)),
                    waitSeconds=run46.time.waits)
    return response


def main():
    # Run as a standalone process beside the phase 46 frozen inputs.
    assert Path(run46.__file__).parent == Path(__file__).parent
    tasks = run46.rows("blind.jsonl")
    assert len(tasks) == 300
    original = run46.time
    try:
        run46.time = AttemptClock()
        with ThreadPoolExecutor(max_workers=3) as pool:
            for result in pool.map(timed, tasks):
                print(json.dumps(result, ensure_ascii=False), flush=True)
    finally:
        run46.time = original


if __name__ == "__main__":
    main()
