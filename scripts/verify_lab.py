"""Exercise the authenticated lab. Only publishes or withdraws a fresh sandbox document."""

import argparse
import json
import os
import time
import uuid
from concurrent.futures import ThreadPoolExecutor

from lab import LAB, Failure, api, cases, query

checks = []


def check(name, ok):
    if not ok:
        raise RuntimeError(name)
    checks.append(name)
    print("OK", name, flush=True)


def denied(name, status, *args):
    try:
        api(*args)
    except Failure as e:
        check(name, str(e).startswith(str(status)))
    else:
        raise RuntimeError(name + " unexpectedly succeeded")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--name", default="ops")
    name = parser.parse_args().name
    if not name.replace("-", "").replace("_", "").isalnum():
        parser.error("invalid report name")
    ids = "sandbox-" + uuid.uuid4().hex[:10]
    payload = {
        "documentId": ids,
        "filename": ids + ".md",
        "knowledgeSpace": "sandbox",
        "version": 1,
        "trustLevel": "OFFICIAL",
        "dimensions": {},
        "content": f"# 白鹭实验规程\n\n{ids} 的交接地点是白鹭会议室。",
    }
    denied("missing token", 401, "/lab/runs", "unknown")
    prior = os.environ["RERAG_TOKEN_EDITOR"]
    try:
        os.environ["RERAG_TOKEN_EDITOR"] = os.environ["RERAG_TOKEN_TRAINEE"]
        denied("wrong actor", 401, "/lab/runs", "editor")
    finally:
        os.environ["RERAG_TOKEN_EDITOR"] = prior
    denied("read-only identity", 403, "/knowledge-bases/sandbox/documents", "trainee", payload)
    denied("audit role isolation", 403, "/lab/audit", "editor")
    denied("diagnostic role isolation", 403, "/lab/diagnose", "auditor", {"question": "test"})
    denied("no direct publication", 403, "/knowledge-bases/sandbox/documents", "editor", payload)
    path = "/lab/submissions"
    result = api(path, "editor", payload)
    item = path + "/" + result["id"]
    check("pending", result["state"] == "PENDING")
    denied("duplicate submit", 409, path, "editor", payload)
    denied("independent reviewer", 403, item + "/approve", "editor", {})
    check("preview", ids in api(item, "approver")["proposed"])
    check("approve", api(item + "/approve", "approver", {})["state"] == "PUBLISHED")
    denied("duplicate approval", 409, item + "/approve", "approver", {})
    q = {"question": "白鹭实验规程的交接地点是什么？", "dimensions": {}}
    rank = lambda user: api("/lab/rank", user, q)["rankings"]["ranked"]
    check("published", any(h["chunkId"].startswith(ids + ":") for h in rank("trainee")))
    check("space isolation", all(not h["chunkId"].startswith(ids + ":") for h in rank("learner")))
    api("/documents/" + ids + "?version=1", "approver", method="DELETE")
    check("withdrawal", all(not h["chunkId"].startswith(ids + ":") for h in rank("trainee")))
    check(
        "audit recorded",
        any("approve" in line["operation"] for line in api("/lab/audit", "auditor")),
    )
    user, prompt = query(cases(["B01"])[0])
    ans = api("/answers", user, prompt)
    check(
        "feedback",
        api(
            "/lab/feedback", user, {"traceId": ans["traceId"], "positive": True, "note": "实验回放"}
        )["saved"],
    )
    denied(
        "protect feedback",
        404,
        "/lab/feedback",
        "learner",
        {"traceId": ans["traceId"], "positive": False, "note": "test"},
    )
    samples = {}
    for n in (1, 2, 4):
        start = time.monotonic()
        with ThreadPoolExecutor(n) as pool:
            r = list(pool.map(lambda _: api("/lab/rank", user, prompt), range(n)))
        check("rank concurrency " + str(n), all(rec["rankings"]["vectorAvailable"] for rec in r))
        samples[str(n)] = round((time.monotonic() - start) * 1000)
    (LAB / "reports" / f"{name}.json").write_text(
        json.dumps({"checks": checks, "batchMs": samples}, indent=2) + "\n", "utf8"
    )


if __name__ == "__main__":
    main()
