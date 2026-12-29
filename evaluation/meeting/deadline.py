"""Exercise a short primary chat deadline on an isolated replica. No public fault endpoint."""

import json
import re
import subprocess
import time
from datetime import datetime, timezone
from urllib.request import urlopen

from lab import archive, emit, stamp
from pressure import metrics
from scenario import TASKS
from trials import trial


def command(*args):
    return subprocess.check_output(
        ["docker", *args],
        cwd="/opt/rerag-demo",
        stdin=subprocess.DEVNULL,
        text=True,
        timeout=60,
    ).strip()


def ready(cid):
    for attempt in range(60):
        if command("inspect", "-f", "{{.State.Running}}", cid) != "true":
            raise RuntimeError("Canary exited")
        try:
            with urlopen(
                "http://127.0.0.1:18089/actuator/health", timeout=2
            ) as response:
                if json.load(response)["status"] == "UP":
                    return
        except OSError:
            pass
        time.sleep(2)
    raise TimeoutError("No health receipt")


def main(name):
    if metrics()["MemAvailable"] < 1100:
        raise RuntimeError("Insufficient headroom for an extra replica")
    with archive(name) as f:
        emit(f, snapshot=stamp(), metrics=metrics(), timeoutMs=10)
        cid = command(
            "compose",
            "-f",
            "compose.demo.yaml",
            "run",
            "--rm",
            "-d",
            "--no-deps",
            "-p",
            "127.0.0.1:18089:8080",
            "-e",
            "SPRING_AI_OPENAI_CHAT_TIMEOUT=10ms",
            "-e",
            "RERAG_SECONDARY_FAILOVER=true",
            "-e",
            "RERAG_QUALITY_WORKERS=false",
            "app",
        )
        if not re.fullmatch("[0-9a-f]{64}", cid):
            raise RuntimeError("Unexpected canary id")
        tasks = [t for t in TASKS if t.id in {"S01", "G01", "O01"}]
        try:
            ready(cid)
            emit(f, metrics=metrics())
            for t in tasks:
                emit(f, mode="deadline", **trial((t, "D"), port=18089))
            logs = command("logs", "--since", "5m", cid)
            emit(f, types=re.findall(r"Model failure type: (\w+)", logs))
        finally:
            command("stop", "--time", "15", cid)
        for t in tasks:
            emit(f, mode="normal", **trial((t, "D")))
        emit(f, metrics=metrics(), finished=datetime.now(timezone.utc).isoformat())


if __name__ == "__main__":
    main("s24-deadline")
