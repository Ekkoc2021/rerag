"""Bounded mixed workload for the demo TLS gateway. Redirect stdout to a new JSONL file."""
import argparse
import time
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from urllib.request import Request

from stability import PRIVATE, RETAIL, Lab, emit

PERIOD = 5
WIDTH = 4
PORTS = (18080, 18082)


def resources(client, port):
    """Never write raw metrics (labels may contain identifiers) or exceptions."""
    users = (PRIVATE / "lab.users").read_text().splitlines()
    key = dict(line.split("=", 1) for line in users if "=" in line)["curator"]
    request = Request(f"http://127.0.0.1:{port}/actuator/prometheus",
                      headers={"X-User-Id": "curator", "Authorization": "Bearer " + key})
    try:
        with client.open(request, timeout=2) as response:
            lines = response.read().decode().splitlines()

        def metric(prefix):
            # Heap pool labels can contain spaces (e.g. "Eden Space").
            values = [float(line.rsplit(None, 1)[-1]) for line in lines if line.startswith(prefix)]
            if not values:
                raise ValueError(prefix)
            return sum(values)

        return {"port": port, "uptime": metric("process_uptime_seconds "),
                    "cpu": metric("process_cpu_usage "), "threads": metric("jvm_threads_live_threads "),
                    "active": metric("hikaricp_connections_active{"),
                    "heapMiB": round(metric('jvm_memory_used_bytes{area="heap"') / 1048576, 2)}
    except (OSError, ValueError, IndexError) as error:
        return {"port": port, "failure": type(error).__name__}


def sample(lab, batch, lane, origin):
    # One in eight questions uses a unique asOf. Rotate evenly across the four cases.
    fresh = batch % 2 == 0 and (batch // 2) % WIDTH == lane
    index = (batch + 1) * WIDTH + lane
    # A repeated key can naturally expire. Revalidate the response as on initial fill.
    row = lab.sample(index, "fresh" if fresh else "warmup", origin)
    return dict(row, type="sample", batch=batch, lane=lane, fresh=fresh,
                lateMs=round(row["startMs"] - batch * PERIOD * 1000, 3))


def run(minutes):
    lab = Lab(False, "retail")
    if len(RETAIL) != WIDTH:
        raise ValueError("Unexpected profile")
    if lab.measure("warmup", 1, WIDTH)["ok"] != WIDTH:
        raise SystemExit("Warm-up failed")
    batches = minutes * 60 // PERIOD
    origin = time.perf_counter()
    emit({"type": "start", "startUtc": datetime.now(timezone.utc).isoformat(), "minutes": minutes,
              "batches": batches, "periodSec": PERIOD, "concurrency": WIDTH, "profile": "retail", "route": "gateway-tls"})

    def wait_until(seconds):
        time.sleep(max(0, origin + seconds - time.perf_counter()))

    def snapshot():
        emit({"type": "resources", "elapsedSec": round(time.perf_counter() - origin, 3),
                  "apps": [resources(lab.client, port) for port in PORTS]})

    failures = 0
    next_snapshot = 0
    with ThreadPoolExecutor(max_workers=WIDTH) as pool:
        for batch in range(batches):
            due = batch * PERIOD
            wait_until(due)
            if time.perf_counter() - origin >= due + PERIOD:
                emit({"type": "skipped", "batch": batch})
                continue
            tasks = [pool.submit(sample, lab, batch, lane, origin) for lane in range(WIDTH)]
            rows = [task.result() for task in tasks]
            for row in rows:
                emit(row)
            failures = failures + 1 if any(not row["ok"] for row in rows) else 0
            if failures >= 3 or any(row["http"] == 429 for row in rows):
                emit({"type": "abort", "batch": batch})
                raise SystemExit("Safety stop")
            if due >= next_snapshot:
                snapshot()
                next_snapshot = due + 60
    wait_until(minutes * 60)
    snapshot()
    emit({"type": "end", "endUtc": datetime.now(timezone.utc).isoformat(),
              "elapsedSec": round(time.perf_counter() - origin, 3)})


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--minutes", type=int, choices=range(1, 121), default=30)
    run(parser.parse_args().minutes)
