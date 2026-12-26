"""Host-only acceptance probe. Never export credentials, documents, questions or responses."""

import json
import ssl
import uuid
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPSHandler, ProxyHandler, Request, build_opener

PRIVATE = Path("/etc/rerag/demo")
PRIMARY = "http://127.0.0.1:18080/api/v1"
REPLICA = "http://127.0.0.1:18082/api/v1"
EDGE = "https://127.0.0.1:18443"
BLUE = EDGE + "/blue/api/v1"
CLIENT = build_opener(
    ProxyHandler({}),
    HTTPSHandler(context=ssl.create_default_context(cafile=str(PRIVATE / "edge.crt"))),
)
checks = []


def call(base, path, user, payload=None, method=None, blue=None):
    tenant = base == BLUE if blue is None else blue
    users = (PRIVATE / ("blue.users" if tenant else "lab.users")).read_text()
    token = dict(line.split("=", 1) for line in users.splitlines() if "=" in line)[user]
    headers = {
        "Content-Type": "application/json",
        "X-User-Id": user,
        "Authorization": "Bearer " + token,
    }
    body = None if payload is None else json.dumps(payload).encode()
    with CLIENT.open(Request(base + path, body, headers, method=method), timeout=150) as reply:
        return json.loads(reply.read() or b"{}")


def check(name, ok):
    if not ok:
        raise RuntimeError(name)
    checks.append(name)


def main():
    with CLIENT.open(EDGE + "/actuator/health", timeout=12) as res:
        check("https", json.load(res)["status"] == "UP")
    for base in (BLUE, EDGE + "/api/v1"):
        try:
            call(base, "/lab/runs", "learner", blue=base != BLUE)
        except HTTPError as err:
            check("reject foreign identity", err.code == 401)
        else:
            raise RuntimeError("unexpected cross-tenant identity")
    question = {
        "question": "北区营业厅办理青芽套餐的月费是多少？",
        "asOf": "2026-06-07T09:05:00Z",
        "dimensions": {"region": "north", "channel": "shop"},
    }
    first = call(PRIMARY, "/answers", "shop", question)
    second = call(REPLICA, "/answers", "shop", question)
    check(
        "replica cache",
        first["outcome"] == "ANSWER_READY"
        and second["cached"]
        and first["answer"] == second["answer"],
    )
    doc = "accept-" + uuid.uuid4().hex[:12]
    owners = []
    try:
        for base, place in [(PRIMARY, "松林礼堂"), (BLUE, "星湾会场")]:
            call(
                base,
                "/knowledge-bases/course/documents",
                "curator",
                {
                    "documentId": doc,
                    "knowledgeSpace": "course",
                    "filename": "probe.md",
                    "version": 1,
                    "content": "# 云鸟园区验收演习\n\n云鸟园区验收演习签到地点为" + place + "。",
                },
            )
            owners.append(base)
        for base, place, foreign in [
            (REPLICA, "松林礼堂", "星湾会场"),
            (BLUE, "星湾会场", "松林礼堂"),
        ]:
            result = call(
                base, "/lab/rank", "learner", {"question": "云鸟园区验收演习签到地点在哪里？"}
            )
            found = [
                h["text"]
                for h in result["rankings"]["ranked"]
                if h["chunkId"].startswith(doc + ":")
            ]
            check(
                "same document ID isolated",
                bool(found) and all(place in t and foreign not in t for t in found),
            )
        after = call(REPLICA, "/answers", "shop", question)
        check("replica cache invalidation", not after["cached"])
    finally:
        for base in owners:
            call(base, "/documents/" + doc + "?version=1", "curator", method="DELETE")
    check("withdrew only probe releases", len(owners) == 2)
    print(json.dumps({"checks": checks}))


if __name__ == "__main__":
    main()
