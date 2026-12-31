"""Recompute the paired results from archived HTTP measurements. No credentials required."""
import json
import math
import hashlib
import statistics
from collections import Counter
from pathlib import Path
import relations51

root=Path(__file__).parent


def read(name):
    return [json.loads(s) for s in (root/(name+".jsonl")).read_text("utf8").splitlines()]


def verify(folder="", size=60):
    directory=root/folder
    manifest=json.loads((directory/"freeze51.json").read_text())
    for row in (directory/"baseline.sha256").read_text().splitlines():
        digest,name=row.split()
        assert manifest.setdefault(name,digest)==digest
    for name,digest in manifest.items():
        assert hashlib.sha256((directory/name).read_bytes()).hexdigest()==digest,name
    gold=read(folder+"blind51")
    assert len(gold)==len({q["id"] for q in gold})==len({q["question"] for q in gold})==size
    assert len({q["doc"] for q in gold})==size//4
    assert sorted(Counter(q["scene"] for q in gold).values())==[size//3]*3
    original=read("../mainline/blind")
    assert set(q["question"] for q in gold).isdisjoint(q["question"] for q in original)
    subjects=lambda data:{r["content"].splitlines()[0] for r in data}
    documents=read(folder+"docs51")
    assert subjects(documents).isdisjoint(subjects(read("../mainline/documents")))
    assert {d["documentId"] for d in documents}=={q["doc"] for q in gold}
    assert sorted((d["doc"],d["chunks"]) for d in read(folder+"released"))==sorted(
        (d["documentId"],4) for d in documents)
    if folder:
        assert subjects(documents).isdisjoint(subjects(read("docs51")))
        assert {q["question"] for q in gold}.isdisjoint(q["question"] for q in read("blind51"))
    return {r["id"]:r for r in gold}


def duration(group):
    times=sorted(r["ms"] for r in group if r.get("ms") is not None)
    if not times:
        return {}
    return dict(medianMs=statistics.median(times),p95ms=times[math.ceil(len(times)*.95)-1])


def score(rows):
    return dict(total=len(rows),passed=sum(bool(r["ok"]) for r in rows),**duration(rows))


def evaluate(name,gold):
    data=read(name)
    assert len(data)==2*len(gold)
    assert len({r["trace"] for r in data})==len(data) and all(r["trace"] for r in data)
    assert all(r.get("cached") is False for r in data)
    result={}
    for arm in ("RERAG","ADVANCED"):
        subset=[r for r in data if r["strategy"]==arm]
        assert len(subset)==len(gold) and {r["id"] for r in subset}==gold.keys()
        for r in subset:
            q=gold[r["id"]]
            assert r["sse"]==((int(q["id"][1:])%2==1) ^ (arm=="ADVANCED"))
            if not r["ok"]:
                continue
            if q["unsupported"]:
                assert r["reason"]=="NO_EVIDENCE" and not r["text"] and not r["refs"]
            else:
                assert r["outcome"]=="ANSWER_READY" and len(q["expected"])==len(r["found"])==len(r["said"])
                assert all(r["found"]) and all(r["said"]) and r["refs"]
                if arm=="ADVANCED":
                    assert "GENERATE" in r["steps"]
                    if not name.endswith("blind-before"):
                        assert "CLAIM_AUDIT" in r["steps"]
        positives=[r for r in subset if not gold[r["id"]]["unsupported"]]
        negatives=[r for r in subset if gold[r["id"]]["unsupported"]]
        multi=[r for r in positives if len(gold[r["id"]]["expected"])>1]
        result[arm]=dict(**score(subset),positive=score(positives),multi=score(multi),unsupported=score(negatives),
            refusedPositive=sum(r.get("outcome")=="REFUSED" for r in positives),
            partial=sum(r.get("outcome")=="ANSWER_READY" and not r["ok"] for r in positives),
            excessCitations=[r["id"] for r in positives if len(r.get("refs",[]))>len(gold[r["id"]]["expected"])],
            unsupportedReady=[r["id"] for r in negatives if r.get("outcome")=="ANSWER_READY"],
            failures={r["id"]:r.get("reason") or r.get("outcome") or r.get("error") for r in subset if not r["ok"]},
            byScene={s:score([r for r in subset if gold[r["id"]]["scene"]==s])
                     for s in sorted({item["scene"] for item in gold.values()})},
            json=score([r for r in subset if not r["sse"]]),sse=score([r for r in subset if r["sse"]]),
            routes=Counter(step for r in subset for step in set(r.get("steps",[]))),
            cached=sum(r.get("cached") is True for r in subset))
    return result


def control(name):
    data=read(name)
    assert len(data)==10 and {(r["id"],r["sse"]) for r in data}=={
            (key,sse) for key in ("H18","H44","C1","C2","C3") for sse in (True,False)}
    for r in data:
        assert r["strategy"]==("RERAG" if r["id"].startswith("H") else "ADVANCED")
        if r["strategy"]=="ADVANCED" and r["ok"]:
            assert "GENERATE" in r["steps"]
    return {key:score([r for r in data if r["strategy"]==key]) for key in ("RERAG","ADVANCED")}


def pair(folder, gold):
    before=evaluate(folder+"blind-before",gold)
    after=evaluate(folder+"blind-first",gold)
    delta={}
    for strategy in before:
        old=set(before[strategy]["failures"])
        new=set(after[strategy]["failures"])
        delta[strategy]=dict(gained=sorted(old-new),regressed=sorted(new-old),stillFailing=sorted(old&new))
    return dict(before=before,first=after,delta=delta)


def regression(name):
    rows=read(name)
    assert len(rows)==300 and {r["id"] for r in rows}=={q["id"] for q in read("../mainline/blind")}
    assert all(r["sse"]==bool(int(r["id"][1:])%2) for r in rows)
    first=sorted(r["first"] for r in rows if r["sse"] and r.get("first") is not None and r["first"]>=0)
    steps=Counter()
    for row in rows:
        actions=row.get("steps") or []
        steps.update(actions.split(",") if isinstance(actions,str) else actions)
    return dict(**score(rows),cached=sum(r.get("cached") is True for r in rows),
                firstDeltaCount=len(first),firstDeltaP95=first[math.ceil(.95*len(first))-1] if first else None,
                routes=steps,
                failures=[r["id"] for r in rows if not r["ok"]],
                json=score([r for r in rows if not r["sse"]]),
                sse=score([r for r in rows if r["sse"]]))


def relation_set(name):
    rows=read(name)
    jobs=list(relations51.jobs())
    assert len(jobs)==len(rows)==24
    sources={r["documentId"]:r["content"] for r in read("confirm/docs51")}
    for (case,arm,stream),row in zip(jobs,rows):
        assert (case["id"],arm,stream)==(row["id"],row["strategy"],row["sse"])
        if not case["unsupported"]:
            assert case["expected"][0] in sources[case["doc"]]
        if row["ok"] and case["unsupported"]:
            assert row["reason"]=="NO_EVIDENCE" and not row["text"] and not row["refs"]
    result={}
    for arm in ("RERAG", "ADVANCED"):
        group=[r for r in rows if r["strategy"]==arm]
        result[arm]=dict(**score(group),positive=score(group[::2]),unsupported=score(group[1::2]),
                         failures=[r["id"] for r in group if not r["ok"]])
    return result


def corrected_t13(name):
    # Post-unsealing sensitivity analysis only. Never change a frozen mark.
    data=read(name)
    for row in data:
        if row["id"]=="T13":
            row["ok"]=(row.get("outcome")=="REFUSED" and row.get("reason")=="NO_EVIDENCE"
                       and not row.get("text") and not row.get("refs"))
    return {arm:score([r for r in data if r["strategy"]==arm]) for arm in ("RERAG","ADVANCED")}


def report():
    gold=verify()
    result=pair("",gold)
    result["control"]={f.stem:control(f.stem) for f in sorted(root.glob("control-*.jsonl"))}
    result["legacy"]={name:regression(name) for name in
                      ("../mainline/release50","regression300","regression300-stable","regression300-audit")}
    second=verify("confirm/",24)
    result["confirm"]=pair("confirm/",second)
    result["recheck"]=evaluate("recheck",gold)
    result["relations"]={name:relation_set(name) for name in ("relations-stable","relations-audit")}
    files=["confirm/blind-before","confirm/blind-first","confirm-audit"]
    result["audit24"]=evaluate("confirm-audit",second)
    result["onlyT13Relabeled"]={name:corrected_t13(name) for name in files}
    result["audit60"]=evaluate("audit60",gold)
    notes=read("review-notes")
    assert len({n["id"] for n in notes})==len(notes)
    assert all(n["id"] in gold or n["id"] in second for n in notes)
    assert [n["id"] for n in notes if n["state"]=="label_drift"]==["T13"]
    return result


if __name__=="__main__":
    if not __debug__:
        raise SystemExit("Run without -O to enable archive integrity checks")
    print(json.dumps(report(),indent=2,ensure_ascii=False,sort_keys=True))
