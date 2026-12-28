"""Run on the pilot after installing the optional course-guide example. Uses real model calls."""
import json
import ssl
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPSHandler, ProxyHandler, Request, build_opener

PRIVATE = Path("/etc/rerag/demo")
PRIMARY = "http://127.0.0.1:18080/api/v1"
REPLICA = "http://127.0.0.1:18082/api/v1"
BLUE = "https://127.0.0.1:18443/blue/api/v1"
AGENT = "course-guide@1"
MODEL = "course-flash@1"


def request(base, endpoint, actor="curator", body=None, version=None):
    users = PRIVATE / ("blue.users" if base == BLUE else "lab.users")
    token = dict(line.split("=", 1) for line in users.read_text().splitlines() if "=" in line)[actor]
    headers = {
        "X-User-Id": actor,
        "Authorization": "Bearer " + token,
        "Content-Type": "application/json",
    }
    if version:
        headers["X-Rerag-Agent"] = version
    data = json.dumps(body).encode() if body else None
    client = build_opener(ProxyHandler({}), HTTPSHandler(context=ssl.create_default_context(cafile=PRIVATE / "edge.crt")))
    try:
        with client.open(Request(base + endpoint, data=data, headers=headers), timeout=150) as reply:
            assert "no-store" in reply.headers.get("Cache-Control", "")
            if version:
                assert reply.headers.get("X-Rerag-Agent") == version
            return reply.status, json.load(reply)
    except HTTPError as error:
        error.close()
        return error.code, None


def read(base, endpoint="/governance", actor="curator"):
    code, data = request(base, endpoint, actor)
    assert code == 200, code
    return data


def run():
    before = read(PRIMARY)
    assert before == read(REPLICA)
    assert before["catalog"]["active"].get("course-guide") == AGENT
    assert before["catalog"]["agents"][AGENT]["modelRef"] == MODEL
    assert AGENT not in read(BLUE)["catalog"]["agents"]
    available = read(REPLICA, "/agents", "learner")
    assert any(item["ref"] == AGENT for item in available)
    print("Replica consistent, blue catalog isolated, no-store verified")

    def probe(base):
        body = {"ref": MODEL, "revision": before["revision"]}
        return request(base, "/governance/probe", body=body)[0]

    with ThreadPoolExecutor(max_workers=2) as executor:
        outcomes = sorted(executor.map(probe, [PRIMARY, REPLICA]))
    assert outcomes == [200, 409], outcomes
    after = read(REPLICA)
    assert after["revision"] == before["revision"] + 1
    assert after["events"][0]["operation"] == "PROBE_OK"
    assert after == read(PRIMARY)
    print("Concurrent probes", outcomes, "revision", after["revision"])

    # Use the same instant, identity, question and dimensions so only the version differs.
    body = {
        "question": "北区营业厅青芽套餐的月费是多少？",
        "dimensions": {"region": "north", "channel": "shop"},
        "asOf": datetime.now(timezone.utc).replace(year=2026, month=6, day=8).isoformat(),
    }
    for base, ref, cached in [(PRIMARY, AGENT, False), (REPLICA, AGENT, True), (REPLICA, None, False)]:
        status, data = request(base, "/answers", "shop", body, ref)
        assert status == 200, status
        print(ref or "default", data["outcome"], "cached", data["cached"], "citations", len(data["citations"]))
        assert data["outcome"] == "ANSWER_READY" and data["citations"] and not data["degraded"]
        assert "30" in data["answer"] and "GEL" in data["answer"]
        assert any(item["chunkId"].startswith("branch:") for item in data["citations"])
        assert data["cached"] == cached


if __name__ == "__main__":
    run()
