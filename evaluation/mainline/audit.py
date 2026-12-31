"""Check archived measurements without any infrastructure. Explicit failures count in the denominator."""
import json, sys, math
from collections import Counter
from run46 import ROOT, rows

gold={q["id"]:q for q in rows("blind.jsonl")}
assert len(gold)==300 and set(Counter(q["scene"] for q in gold.values()).values())=={100}


def report(file, partial=False):
    data=[json.loads(s) for s in (ROOT/file).read_text("utf8").splitlines()]
    assert len(data)==len({r["id"] for r in data}) and (partial or len(data)==300)
    for row in data:
        case=gold[row["id"]]
        if row.get("ok"):
            if case["kind"]=="unsupported":
                assert row["outcome"]=="REFUSED" and row["reason"]=="NO_EVIDENCE"
            else:
                needed=list(range(len(case["expected"])))
                assert row["found"]==row["supported"]==needed and row["live"]
                assert row["outcome"]=="ANSWER_READY" and row["refs"]
    def describe(group):
        durations=sorted(r["ms"] for r in group if r.get("ms") is not None)
        p95=durations[math.ceil(.95*len(durations))-1] if durations else None
        return f'{sum(bool(r["ok"]) for r in group)}/{len(group)} p95={p95}'
    print(file,describe(data),Counter(r.get("reason") or r.get("outcome") or r.get("error") for r in data))
    for dim in ["scene","kind","sse"]:
        groups={}
        for row in data:
            groups.setdefault((row if dim=="sse" else gold[row["id"]]).get(dim),[]).append(row)
        print(dim,{k:describe(v) for k,v in groups.items()})
    print("failed", [r["id"] for r in data if not r["ok"]][:15])


if __name__=="__main__":
    for file in sys.argv[1:]:
        if file.endswith(".jsonl"):
            report(file,"--partial" in sys.argv)
