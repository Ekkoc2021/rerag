"""Live HTTP evaluation. No case IDs, expected fields or examples in the request."""
import hashlib
import json
import re
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from run46 import send, normal

ROOT=Path(__file__).parent


def load(name):
    frozen=json.loads((ROOT/"freeze51.json").read_text())
    raw=(ROOT/name).read_bytes()
    if hashlib.sha256(raw).hexdigest()!=frozen[name]:
        raise ValueError("fixture changed")
    return [json.loads(row) for row in raw.splitlines()]


def publish(doc):
    path="documents/"+doc["documentId"]
    previous=send(path,None,"curator")[0]
    if previous.get("error")!=404:
        raise RuntimeError("Expect a clean lab without matching document IDs")
    r=send("knowledge-bases/course/documents",doc,"curator")[0]
    if r.get("chunkCount")!=4:
        raise RuntimeError("Publish failed: "+str(r.get("error","chunks")))
    return dict(doc=doc["documentId"],chunks=r["chunkCount"])


def regressions():
    return [
        ("H18","晚霞融合卡一个月花多少钱，最少得签几个月？",18,["月租99元","合约期十二个月"]),
        ("H44","值班碰到林泉交换环路，从哪儿入手，什么情况允许关单？",44,["先看生成树变化","确认环路清除且稳定一小时"]),
        ("C1","榆港轻享卡是否能保证每月10GB国内流量，月租是多少？",1,["10GB","29元"]),
        ("C2","海棠宽带城区报修承诺的回电时限是多少？",40,["两小时"]),
        ("C3","虹桥核心环丢包是否保证二十分钟内恢复？请说明销障条件。",41,["稳定二十分钟"]),
    ]


def jobs(kind):
    if kind=="control":
        for key,q,number,expected in regressions():
            for stream in [False,True]:
                case=dict(id=key,question=q,doc=f"main46-{number:03}",expected=expected,unsupported=False)
                yield case,("RERAG" if key.startswith("H") else "ADVANCED"),stream
    elif kind=="blind":
        for case in load("blind51.jsonl"):
            for strategy in ["RERAG","ADVANCED"]:
                yield case,strategy,(int(case["id"][1:])%2==1) ^ (strategy=="ADVANCED")
    else:
        raise ValueError(kind)


def run(job):
    case,strategy,stream=job
    row=dict(id=case["id"],strategy=strategy,sse=stream)
    try:
        r,h,ms=send("answers/stream" if stream else "answers",dict(question=case["question"],dimensions={}),
                    headers={"X-Rerag-Strategy":strategy})
        steps=h.get("X-Rerag-Steps") or r.get("steps") or []
        citations=r.get("citations",[])
        body=r.get("answer") or ""
        right=[(i+1,c) for i,c in enumerate(citations) if c["chunkId"].startswith(case["doc"]+":")
               and c["documentVersion"]==1]
        cited=set(int(m) for m in re.findall(r"\[(\d+)]",body))
        found=[any(normal(fact) in normal(c["text"]) and i in cited for i,c in right)
               for fact in case["expected"]]
        said=[normal(fact) in normal(body) for fact in case["expected"]]
        outcome=r.get("outcome",r.get("error","MISSING"))
        if case["unsupported"]:
            ok=outcome=="REFUSED" and r.get("refusalReason")=="NO_EVIDENCE" and not body and not citations
        else:
            ok=outcome=="ANSWER_READY" and all(found) and all(said) and len(right)==len(citations)
        if case["id"]=="C3":
            ok=ok and bool(re.search("不能|无法|不代表|未(提供|承诺|保证)|并非|不等于|不保证|没有|不承诺",body))
        row.update(ok=ok,outcome=outcome,reason=r.get("refusalReason"),detail=r.get("refusalDetail"),
                   ms=ms,first=r.get("stats",{}).get("firstDeltaMs"),trace=r.get("traceId"),cached=r.get("cached"),
                   steps=steps.split(",") if isinstance(steps,str) else steps,
                   refs=[c["chunkId"] for _,c in right],found=found,said=said,
                   text=body[:650] if right and len(right)==len(citations) else "")
    except Exception as e:
        row.update(ok=False,error=type(e).__name__)
    return row


if __name__=="__main__":
    mode=sys.argv[1]
    with ThreadPoolExecutor(max_workers=int(sys.argv[2]) if len(sys.argv)>2 else 2) as pool:
        data=pool.map(publish,load("docs51.jsonl")) if mode=="publish" else pool.map(run,jobs(mode))
        for r in data:
            print(json.dumps(r,ensure_ascii=False),flush=True)
