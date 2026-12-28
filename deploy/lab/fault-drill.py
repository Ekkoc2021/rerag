"""Host-only, requires stability.py alongside. Faults are confined to a temporary Docker instance."""
import json
import re
import subprocess
import sys
import time
from pathlib import Path
from urllib.request import Request

from stability import Lab, PRIVATE, CANARY, emit


def command(*args):
    return subprocess.check_output(args, cwd="/opt/rerag-demo", text=True, timeout=45).strip()


def metrics(client):
    users = (PRIVATE / "lab.users").read_text().splitlines()
    token = dict(line.split("=", 1) for line in users if "=" in line)["curator"]
    req = Request(CANARY + "/actuator/prometheus",
                  headers={"X-User-Id": "curator", "Authorization": "Bearer " + token})
    with client.open(req, timeout=10) as response:
        return [line for line in response.read().decode().splitlines()
                if line.startswith(("rerag_chat_circuit_", "rerag_chat_calls_total"))]


def drill(mode):
    # Never alter a running service, secret, proxy or firewall. Publish on loopback only.
    use_backup = mode == "fallback"
    lab = Lab(True)
    cid = command("docker", "compose", "-f", "compose.demo.yaml", "run", "--rm", "-d",
                  "--no-deps", "-p", "127.0.0.1:18089:8080",
                  "-e", "RERAG_CHAT_BASE_URL=http://127.0.0.1:1",
                  "-e", "RERAG_QUALITY_WORKERS=false",
                  "-e", "RERAG_SECONDARY_FAILOVER=" + str(use_backup).lower(), "app")
    if not re.fullmatch("[0-9a-f]{64}", cid):
        raise RuntimeError("Expected a new container ID")
    try:
        for attempt in range(70):
            if command("docker", "inspect", "-f", "{{.State.Running}}", cid) != "true":
                raise RuntimeError("Canary unavailable")
            try:
                with lab.client.open(CANARY + "/actuator/health", timeout=3) as response:
                    if json.load(response)["status"] == "UP":
                        break
            except OSError:
                pass
            time.sleep(2)
        else:
            raise TimeoutError("Canary startup")
        # Reuse exactly the same 4 cache keys twice for fallback. The second pass must remain fresh.
        summary = lab.measure(mode, 1, 8 if use_backup else 5)
        print(json.dumps({"mode": mode, "counters": metrics(lab.client)}), file=sys.stderr)
        if not use_backup and summary["status"] != {"503": 5}:
            raise RuntimeError("Expected a controlled 503 on loss of the only provider")
        if use_backup and summary["degraded"] != 8:
            raise RuntimeError("Missing fallback markers")
    finally:
        subprocess.run(["docker", "stop", "--time", "15", cid], check=True,
                       timeout=25, stdout=subprocess.DEVNULL)


if __name__ == "__main__":
    if len(sys.argv) != 2 or sys.argv[1] not in ("fallback", "unavailable"):
        raise SystemExit("Choose fallback or unavailable")
    drill(sys.argv[1])
