"""Exercise a typed business gateway against a disposable PostgreSQL and a live policy snapshot."""

import json
import os
from pathlib import Path

import psycopg

SCHEMA = """
CREATE TABLE appointments(tenant text,owner_id text, ticket text, revision int,
 state text, slot timestamptz, primary key(tenant,ticket,revision));
INSERT INTO appointments VALUES
('east','u1','K10',1,'booked','2026-06-01T01:00Z'),
('east','u1','K10',2,'booked','2026-06-01T02:00Z'),
('east','u1','K11',1,'pending',null),
('east','u1','K12',1,'booked','2026-06-01T03:00Z'),
('east','u1','K12',2,'cancelled','2026-06-01T03:00Z'),
('east','u2','K13',1,'booked','2026-06-02T00:00Z'),
('west','u1','K14',1,'booked','2026-06-01T00:30Z'),
('east','u2','K15',1,'booked','2026-06-01T00:00Z');
CREATE ROLE school_reader;
GRANT SELECT ON appointments TO school_reader;
"""
LATEST = """WITH latest AS (SELECT DISTINCT ON(ticket) * FROM appointments WHERE tenant=%s
ORDER BY ticket,revision DESC) """
ONE = LATEST + "SELECT state,slot,revision FROM latest WHERE owner_id=%s AND ticket=%s"
COUNT = (
    LATEST
    + "SELECT count(*) FROM latest WHERE state='booked' AND slot >= %s AND slot < %s"
)


def intent(q):
    if "取消" in q or "改约" in q:
        return "HANDOFF"
    if "统计" in q:
        return "COUNT" if q == "统计本区六月一日UTC已预约总量" else "UNSUPPORTED"
    if q == "新装登记什么":
        return "POLICY"
    if q in {
        "我的订单何时上门，新装登记什么",
        "我的订单何时上门，北区营业厅青芽月费多少",
    }:
        return "MIXED"
    if q == "我的订单何时上门" or "新装订单明天几点到场" in q:
        return "ORDER"
    return "UNSUPPORTED"


def answer(db, identity, q, ticket, policy):
    # Identity comes from the test authentication fixture, never model arguments.
    tenant, owner, role = identity
    route = intent(q)
    out = {"route": route}
    if route in {"HANDOFF", "UNSUPPORTED"}:
        return {**out, "result": route}
    if route == "COUNT":
        if role != "supervisor":
            return {**out, "result": "DENIED"}
        n = db.execute(
            COUNT, (tenant, "2026-06-01T00:00Z", "2026-06-02T00:00Z")
        ).fetchone()[0]
        return {**out, "result": "COUNTED", "count": n}
    if route in {"ORDER", "MIXED"}:
        if not ticket:
            return {**out, "result": "CLARIFY_TICKET"}
        row = db.execute(ONE, (tenant, owner, ticket)).fetchone()
        if not row:
            return {**out, "result": "NOT_AVAILABLE"}
        state, slot, revision = row
        if state != "booked" or not slot:
            return {**out, "result": "NO_ACTIVE_SLOT"}
        out.update(slot=slot.isoformat(), revision=revision)
    if route in {"POLICY", "MIXED"}:
        tariff = "青芽" in q
        expected_role = "shop" if tariff else "care"
        terms = ("青芽", "月费", "含税") if tariff else ("装机地址", "期望上门时段")
        if (
            tenant != "east"
            or role != expected_role
            or not policy
            or policy["actor"] != role
            or policy["id"] != ("B01" if tariff else "F01")
            or policy["reason"]
            or not policy["answer"]
            or not any(
                all(term in c["text"] for term in terms) for c in policy["citations"]
            )
        ):
            return {"route": route, "result": "POLICY_UNAVAILABLE"}
        out.update(policy=policy["answer"], trace=policy["trace"])
    return {**out, "result": "ANSWERED"}


if __name__ == "__main__":
    evidence = {
        x["id"]: x
        for x in map(
            json.loads, Path("records/policy32.jsonl").read_text().splitlines()
        )
    }
    order = "我的订单何时上门"
    mixed = order + "，新装登记什么"
    count = "统计本区六月一日UTC已预约总量"
    tests = [
        (order, ticket, "care")
        for ticket in ("K10", "K11", "K12", "K13", "K14", "K99", None)
    ]
    tests += [
        (mixed, "K10", "care"),
        (mixed, "K10", "none"),
        ("新装登记什么", None, "care"),
        (count, None, "supervisor"),
        (count, None, "care"),
        ("取消预约", "K10", "care"),
        ("我的宽带新装订单明天几点到场？请给出具体钟点。", None, "care"),
        ("统计其他地区", None, "care"),
        (mixed, "K13", "care"),
        (order + "，北区营业厅青芽月费多少", "K10", "shop"),
        (order + "，北区营业厅青芽月费多少", "K10", "care"),
    ]
    with psycopg.connect(
        host="school-db",
        user="postgres",
        password=os.environ["POSTGRES_PASSWORD"],
        autocommit=True,
    ) as db:
        db.execute(SCHEMA)
        db.execute("SET ROLE school_reader")
        db.execute("SET default_transaction_read_only=on")
        db.execute("SET TIME ZONE 'UTC'")
        for i, (q, t, kind) in enumerate(tests):
            identity = ("east", "u1", "care" if kind == "none" else kind)
            result = answer(
                db,
                identity,
                q,
                t,
                None if kind == "none" else evidence["B01" if "青芽" in q else "F01"],
            )
            print(
                json.dumps(
                    {"case": i, "q": q, "ticket": t, "access": kind, **result},
                    ensure_ascii=False,
                )
            )
