"""One approved learner, fixed arrival rate and bounded execution. Run beside frozen run46 and latency52."""
from concurrent.futures import ThreadPoolExecutor
from collections import deque
import json
import time
import run46
from latency52 import AttemptClock, timed

GAP = .56


def main():
    jobs = run46.rows("blind.jsonl")
    assert len(jobs) == 300
    run46.time = AttemptClock()
    start = time.monotonic()

    def execute(index, job):
        dispatched = time.monotonic()
        row = timed(job)
        row.update(plannedMs=round(index*GAP*1000), sentMs=round((dispatched-start)*1000),
                   endMs=round((time.monotonic()-start)*1000))
        return row

    pending = deque()
    next_request = start
    with ThreadPoolExecutor(max_workers=3) as pool:
        for i, job in enumerate(jobs):
            if len(pending) == 3:
                print(json.dumps(pending.popleft().result(), ensure_ascii=False), flush=True)
            time.sleep(max(0, next_request-time.monotonic()))
            pending.append(pool.submit(execute, i, job))
            next_request = time.monotonic()+GAP
        for task in pending:
            print(json.dumps(task.result(), ensure_ascii=False), flush=True)


if __name__ == '__main__':
    main()
