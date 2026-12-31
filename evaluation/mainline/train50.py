"""Only on the primary synthetic lab, without other operators publishing at the same time."""
import json
from run46 import rows, send

route="improvement/ranker"


def log(step, value):
    print(json.dumps({"step":step,"value":value},ensure_ascii=False),flush=True)


def call(suffix="", data=None):
    return send(route+suffix,data,"curator")[0]


def probe(arm, actor, preview=False):
    headers={"X-Rerag-Rank-Preview":"1"} if preview else {}
    questions=[q for q in rows("blind.jsonl") if q["kind"]=="pair"][:6]
    for i,q in enumerate(questions):
        stream=i%2==1
        result,h,ms=send("answers/stream" if stream else "answers",
                         dict(question=q["question"], dimensions={}),actor,headers)
        steps=h.get("X-Rerag-Steps") or result.get("steps") or []
        log(arm,dict(id=q["id"],sse=stream,steps=steps,ms=ms,error=result.get("error"),
                     outcome=result.get("outcome"),cached=result.get("cached")))


def run():
    original=call()
    assert "release" in original,original.get("error")
    previous=original["release"]
    assert not previous.get("id"),"active operator experiment"
    log("forbidden",send(route,None)[0].get("error"))
    overview=send("improvement",None,"curator")[0]
    ids=[d["id"] for d in overview["versions"] if d["id"] not in overview["retired"] and d["size"]>=5]
    assert len(ids)==1
    if overview["retired"]:
        log("withdrawn",call("/train",{"dataset":overview["retired"][0]}).get("error"))
    model=call("/train",{"dataset":ids[0]})
    log("trained",model)
    assert model["current"] and model["ceiling"]==0
    assert call("/train",{"dataset":ids[0]})["id"]==model["id"]
    request=dict(previous=previous["revision"],id=model["id"],percent=0)
    log("unsafe",call("/rollout",dict(request,percent=10)).get("error"))
    release=call("/rollout",request)
    log("shadow",release)
    try:
        log("stale-revision",call("/rollout",request).get("error"))
        log("sample-gate",call("/rollout",dict(request,previous=release["revision"],percent=10)).get("error"))
        probe("shadow-path","learner")
        probe("preview-path","curator",True)
        denied=send("answers",dict(question=rows("blind.jsonl")[0]["question"]),
                    "learner",{"X-Rerag-Rank-Preview":"1"})[0]
        log("preview-denied",denied.get("error"))
        log("counters",{k:v for k,v in call().items() if k not in ("models","release")})
    finally:
        reset=call("/rollout",dict(previous=release["revision"],id=None,percent=0))
        log("rollback",reset)
        assert reset["revision"]>release["revision"] and not call()["release"].get("id")
    probe("restored","learner")


if __name__=="__main__":
    run()
