"""Drive both roles against the isolated order service. No external dispatch."""

import time
import uuid
from concurrent.futures import ThreadPoolExecutor

from assets import CLOUD, PATH, check
from lab import archive, call, emit, need, stamp
from scenario import TASKS
from seed import sync

BASE = "meeting/orders"


def form(f, code):
    question = next(t for t in TASKS if t.id == "C05")
    r = need("answers", question.request(), "operator", backend="GRAPH_LOCAL")
    assert r["citations"] and "前台" in r["answer"]
    trace = r["traceId"]
    need("meeting/journal", {"trace": trace, "decision": "HANDOFF"}, "operator")
    data = {"trace": trace, "code": code, "symptom": "NO_SIGNAL"}
    with ThreadPoolExecutor(2) as pool:
        tickets = list(pool.map(lambda _: need(BASE, data, "operator"), range(2)))
    emit(f, event="concurrent drafts", results=tickets)
    assert tickets[0] == tickets[1] and tickets[0]["state"] == "DRAFT"
    return tickets[0]


def change(f, actor, t, action, state, fix=None, expected=200, lost=False):
    payload = {
        "ticket": t["id"],
        "request": str(uuid.uuid4()),
        "revision": t["revision"],
        "action": action,
        "fix": fix,
    }
    status, receipt, ms = call(BASE + "/change", payload, actor)
    if lost:
        del receipt
        current = need(BASE + "?id=" + t["id"], actor=actor, port=18082)
        receipt = need(BASE + "/change", payload, actor)
        emit(
            f,
            event="discard receipt, query replica and retry",
            current=current,
            retry=receipt,
        )
        assert current == [receipt]
        assert call(BASE + "/change", {**payload, "action": "REVIEW"}, actor)[0] == 409
    emit(
        f,
        event=action,
        actor=actor,
        request=payload,
        status=status,
        ms=ms,
        receipt=receipt,
    )
    assert status == expected
    if expected == 200:
        assert receipt["state"] == state and receipt["revision"] == t["revision"] + 1
        return receipt


def run(f):
    emit(f, before=stamp(), locations=need(BASE + "/locations", actor="operator"))
    assert call(BASE, actor="shop")[0] == 403
    t = form(f, "QS-YF-01")
    path = BASE + "?id=" + t["id"]
    assert need(path, actor="staff") == []
    change(f, "supervisor", t, "CONFIRM", None, expected=404)
    cloud = {**CLOUD, "version": 2}
    need(PATH, cloud)
    change(f, "operator", t, "CONFIRM", None, expected=409)
    check(cloud, "scan44.png", "READY", f)
    change(f, "operator", t, "CONFIRM", None, expected=409)
    t = form(f, "QS-YF-01")
    export = BASE + "/experience?id=" + t["id"]
    start = time.monotonic()
    t = change(f, "operator", t, "CONFIRM", "SUBMITTED", lost=True)
    assert not t.get("team")
    change(f, "operator", t, "ACCEPT", None, expected=403)
    t = change(f, "staff", t, "ACCEPT", "ACCEPTED")
    assert t["team"] == "青杉小组" and not t.get("basis")
    emit(f, confirmToAcceptMs=round((time.monotonic() - start) * 1000, 2))
    change(f, "staff", t, "RESOLVE", None, expected=400)
    t = change(f, "staff", t, "RESOLVE", "RESOLVED", "CABLE")
    assert call(export, {})[0] == 409
    t = change(f, "operator", t, "REOPEN", "SUBMITTED")
    t = change(f, "staff", t, "ACCEPT", "ACCEPTED")
    t = change(f, "staff", t, "RESOLVE", "RESOLVED", "SWITCH")
    t = change(f, "operator", t, "REVIEW", "REVIEWED")
    assert t["fix"] == "SWITCH" and call(export, {}, "staff")[0] == 403
    doc = need(export, {})
    url = "documents/" + doc["documentId"]
    hidden = call(url, actor="operator")[0]
    staff = call(url, actor="staff")[0]
    emit(
        f,
        event="publish",
        doc=doc,
        operator=hidden,
        staff=staff,
        after=stamp(),
        vectors=sync(),
    )
    assert hidden == 404 and staff == 200


if __name__ == "__main__":
    with archive("s23-orders") as f:
        run(f)
