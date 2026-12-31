from audit import read_lines

import sys

first = "--first" in sys.argv
archive = "s44-first.jsonl" if first else "s44-verbatim.jsonl" if "--verbatim" in sys.argv else "s44-proof.jsonl"
rows = read_lines(archive)
for group, expected in (("unseen",24),("frozen",24),("negative",6),("check",18),("live",3)):
    data = [r for r in rows if r["group"] == group]
    assert len(data) == expected
    if group in ("unseen","frozen"):
        before = sum(set(r["expected"]) <= set(r["candidates"]) for r in data)
        bad = [r for r in data if set(r["expected"]) != set(r["actual"])]
        print(group, "top3 full", before, "exact sources after", len(data)-len(bad))
        print([(r["key"],r["expected"],r["actual"],r["outcome"]) for r in bad])
        if not first:
            assert not bad and all(r["outcome"] == "VERIFIED" for r in data)
    else:
        print(group,sum(r["actual"]==r["expected"] for r in data),"/",len(data))
        if group != "live":
            assert all(r["actual"]==r["expected"] and (r["actual"]=="VERIFIED" or r["count"]==0) for r in data)
        else:
            print([(r["scene"],r["outcome"],r["review"]) for r in data])
