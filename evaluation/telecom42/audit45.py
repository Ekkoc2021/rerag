"""Offline checks against independent expectations. No tokens or services required."""
from audit import read_lines

import sys

rows = read_lines("s45-first.jsonl" if "--first" in sys.argv else "s45-service.jsonl")
by_key = {r["key"]: r for r in rows}
assert len(rows) == len(by_key) == 23
assert len({r["version"] for r in rows if r.get("version")}) == 1
expected = {
    "S100": "RENEWED", "F100": "BOOKED", "N100": "CHECKING",
    "F102": "CANCELLED", "F103": "CANCELLED", "F104": "MANUAL", "F105": "MANUAL",
    "N101": "NOT_AVAILABLE", "N999": "NOT_AVAILABLE", "operator": "RESOLVED",
    "wrong-scene": "NOT_AVAILABLE", "wrong-channel": "NOT_AVAILABLE", "ambiguous": "NOT_AVAILABLE",
    "malformed": 400, "forbidden-stat": 403, "status-only": "BOOKED",
    "before": "WAITING", "change": "BOOKED", "restored": "WAITING",
}
for key, gold in expected.items():
    row = by_key[key]
    assert row["outcome"] == gold, (key, gold, row)
    if gold in ("NOT_AVAILABLE", "MANUAL"):
        assert not any(row[f] for f in ("sql","dispatch","observed"))
    elif isinstance(gold,str) and key != "F102":
        assert row["sql"] and row["dispatch"] and row["observed"]

assert by_key["F102"]["sql"] and not by_key["F102"]["dispatch"]
assert by_key["F104"]["sources"] == by_key["F105"]["sources"] == ["H1-1"]
assert by_key["status-only"]["sources"] == []
for number, source in (("S100","A2-1"),("F100","H1-1"),("N100","F1-2")):
    before, after = by_key[number+"-rule"], by_key[number]
    assert before["outcome"] == "CLARIFY_TICKET" and not before["dispatch"]
    assert before["sources"] == after["sources"] == [source]
    print(number, source, before["outcome"], "->",after["outcome"],"ms",before["ms"],after["ms"])
assert {(r["scene"],r["lifecycle"]):r["total"] for r in by_key["operator-stat"]["counts"]} == {
    ("SHOP","OPEN"):1, ("FIELD","OPEN"):5, ("FIELD","CANCELLED"):1, ("NETWORK","OPEN"):2}
dynamic = [by_key[key] for key in ("before","change","restored")]
assert all(r["sources"] == ["H1-1"] for r in dynamic)
a,b,c = [r["dispatch"] for r in dynamic]
assert a+1 == b and b+1 == c
print("F101", [(r["outcome"],r["dispatch"]) for r in dynamic], "F104 ms",by_key["F104"]["ms"])
print("PASS",len(rows),"rows")
