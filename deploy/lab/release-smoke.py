"""Verify a live, uncached business question on an isolated deployment before promotion."""

import json
import sys
from datetime import datetime, timezone
from pathlib import Path
from urllib.request import ProxyHandler, Request, build_opener

if sys.argv[1] not in ("18080", "18082"):
    raise SystemExit("invalid target")
token = dict(
    line.split("=", 1)
    for line in Path("/etc/rerag/demo/lab.users").read_text().splitlines()
    if "=" in line
)["shop"]
url = "http://127.0.0.1:" + sys.argv[1] + "/api/v1/answers"
payload = {
    "question": "北区营业厅青芽套餐的月费是多少？",
    "dimensions": {"region": "north", "channel": "shop"},
    "asOf": datetime.now(timezone.utc).replace(year=2026, month=6, day=8).isoformat(),
}
req = Request(
    url,
    json.dumps(payload).encode(),
    headers={
        "X-User-Id": "shop",
        "Authorization": "Bearer " + token,
        "Content-Type": "application/json",
    },
)
with build_opener(ProxyHandler({})).open(req, timeout=145) as reply:
    result = json.load(reply)
if (
    result["outcome"] != "ANSWER_READY"
    or result["cached"]
    or result["degraded"]
    or "30" not in result["answer"]
    or "GEL" not in result["answer"]
    or not any(
        c["chunkId"].startswith("branch:") and "30 GEL" in c["text"] for c in result["citations"]
    )
):
    raise SystemExit("Business smoke failed")
print("Fresh verified answer on " + sys.argv[1])
