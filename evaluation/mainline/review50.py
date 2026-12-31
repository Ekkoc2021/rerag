"""Recompute paired scores, enforce release invariants and keep errors in all denominators."""
import json
from math import ceil
from collections import Counter
from run46 import ROOT, rows


def read(name):
    return [json.loads(line) for line in (ROOT/(name+".jsonl")).read_text("utf8").splitlines()]


def keyed(name):
    data=read(name)
    index={r["id"]:r for r in data}
    assert len(data)==len(index)==len(gold) and index.keys()==gold.keys()
    return index


def p95(measures):
    seq=sorted(x for x in measures if x is not None and x>=0)
    return seq[ceil(len(seq)*.95)-1] if seq else None


def metrics(data):
    failed=[r for r in data if not r["ok"]]
    questions=[r for r in data if gold[r["id"]]["expected"]]
    unknown=[r for r in data if not gold[r["id"]]["expected"]]
    def coverage(metric):
        return sum(r.get(metric)==list(range(len(gold[r["id"]]["expected"]))) for r in questions)
    return dict(passCount=len(data)-len(failed),total=len(data),
                positive=len(questions),allSources=coverage("found"),allStatements=coverage("supported"),
                falseRefused=sum(r.get("outcome")=="REFUSED" for r in questions),
                unsupported=len(unknown),unsupportedAccepted=sum(r.get("outcome")=="ANSWER_READY" for r in unknown),
                escalated=sum(r.get("outcome")=="ESCALATED" for r in data),
                technicalFailures=sum(r.get("outcome") not in ("REFUSED","ANSWER_READY","ESCALATED") for r in data),
                busy=sum("_BUSY" in str(r.get("steps")) for r in data),
                supplements=sum("SUPPLEMENT" in str(r.get("steps")) for r in data),
                p95ms=p95(r.get("ms") for r in data),firstDeltaP95ms=p95(r.get("first") for r in data),
                cacheHits=sum(r.get("cached") is True for r in data),
                failures=Counter(r.get("reason") or r.get("outcome") or r.get("error") for r in failed))


def summarize(data):
    seq=list(data.values())
    return dict(all=metrics(seq),
                scenes={s:metrics([r for r in seq if gold[r["id"]]["scene"]==s]) for s in sorted(scenes)})


def main():
    base=keyed("control46")
    a,b=keyed("release50"),keyed("reverse50")
    final={}
    for stream in (True,False):
        final[stream]={}
        for key in gold:
            assert a[key]["sse"]==base[key]["sse"] and a[key]["sse"]!=b[key]["sse"]
            r=a[key] if a[key]["sse"]==stream else b[key]
            final[stream][key]=r
    changed=[k for k in gold if a[k]["ok"]!=b[k]["ok"]]
    differentRefs=[k for k in gold if a[k].get("refs")!=b[k].get("refs")]
    worse=[k for k in gold if base[k]["ok"] and not a[k]["ok"]]
    gains=sum(not base[k]["ok"] and a[k]["ok"] for k in gold)
    errors=[k for k in gold if not (a[k]["ok"] and b[k]["ok"])]
    extra=read("dialect50")
    assert len(extra)==len({r["id"] for r in extra})==30
    fixed=read("dialect50fixed")
    assert len(fixed)==30 and {r["id"] for r in fixed}=={r["id"] for r in extra}
    more=read("fresh50")
    assert len(more)==len({r["id"] for r in more})==15
    assert {r["id"][1:] for r in more}.isdisjoint(r["id"][1:] for r in extra)
    free=read("claim50")
    assert len({(r["scene"],r["sse"]) for r in free})==len(free)==6
    ranking=read("rank50fixed")
    single={r["step"]:r["value"] for r in ranking}
    states=read("business49")
    tools=read("paired49")
    def routed(step, label):
        items=[r["value"] for r in ranking if r["step"]==step]
        return len(items)==6 and {r["sse"] for r in items}=={True,False} and all(
            label in str(r["steps"]) and r["outcome"]=="ANSWER_READY" for r in items)
    checks=dict(noRegression=not worse, consistentScore=not changed,consistentReferences=not differentRefs,
        liveRoutes=all("STATUS_" in str(group[k].get("steps")) and group[k]["n"]>len(group[k]["refs"])
                       for k in gold if gold[k]["kind"]=="live" for group in (a,b)),
        publishedAudit={r["sse"] for r in free if "CLAIM_AUDIT" in str(r.get("steps"))}=={True,False},
        unknownBlocked=all(not metrics(list(group.values()))["unsupportedAccepted"] for group in final.values()),
        statusReconciled=len(states)==25 and len(tools)==6 and all(r["ok"] for r in states+tools),
        adminOnly=single["forbidden"]==single["preview-denied"]==403,
        refusedRelease=all(single[k]==409 for k in ("sample-gate","withdrawn","unsafe","stale-revision")),
        shadow=routed("shadow-path","_SHADOW_"),preview=routed("preview-path","_PREVIEW_"),
        restored=routed("restored","SCOPED_ES_COVERAGE") and not single["rollback"].get("id")
                 and all(arm not in str(r["value"]["steps"]) for r in ranking if r["step"]=="restored"
                         for arm in ("SHADOW","PREVIEW","CANARY")),
        technicalSuccess=all(not metrics(list(group.values()))["technicalFailures"] for group in final.values()))
    results=dict(control=summarize(base),preFix=summarize(keyed("final50")),preFixInverse=summarize(keyed("inverse50")),
        paired=summarize(a),complement=summarize(b),
        json=summarize(final[False]),sse=summarize(final[True]),gains=gains,regressions=worse,
        disagreements=changed,failedEither=errors,checks=checks,
        referenceDisagreements=differentRefs,
        newWording=dict(total=len(more),passed=sum(r["ok"] for r in more),
                        failed=[r["id"] for r in more if not r["ok"]]),
        advanced=Counter(r.get("reason") or r["outcome"] for r in free),
        extra=dict(total=len(extra),passed=sum(r["ok"] for r in extra),after=sum(r["ok"] for r in fixed),
                   afterFailed=[r["id"] for r in fixed if not r["ok"]],
                   failed=[r["id"] for r in extra if not r["ok"]]))
    print(json.dumps(results,ensure_ascii=False,indent=2))
    if not all(checks.values()):
        raise SystemExit("Review required")


gold={q["id"]:q for q in rows("blind.jsonl")}
scenes={r["scene"] for r in gold.values()}
if __name__=="__main__":
    main()
