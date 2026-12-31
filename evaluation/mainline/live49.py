"""State checks on both normal chat endpoints. F101 belongs to the synthetic simulator only."""
from run46 import send
from service import flip
import json, uuid


def probe(key, ref, must, actor="learner", scene="海棠宽带城区报修", stream=False, more=None):
    q=scene+"多久回电，当前工单"+ref+"的状态？" if scene else "请查询工单"+ref+"当前状态"
    payload=dict(question=q,dimensions={})
    payload.update(more or {})
    result,h,ms=send("answers/stream" if stream else "answers",payload,actor)
    answer=result.get("answer") or ""
    route=result.get("steps") or h.get("X-Rerag-Steps","").split(",")
    obs=[x for x in result.get("citations",[]) if x["chunkId"].startswith("observation:")]
    ok=must in answer if must else not obs and "已完成复核" not in answer
    print(json.dumps(dict(key=key,sse=stream,ok=ok,ms=ms,steps=route,observations=len(obs),
                          cached=result.get("cached"),outcome=result.get("outcome")),ensure_ascii=False),flush=True)
    return answer


def run():
    for sse in (False,True):
        probe("booked","F100","已预约",stream=sse)
        probe("db-cancel","F102","业务库已撤单",stream=sse)
        probe("api-cancel","F103","调度已撤单",stream=sse)
        probe("deadline","F104","人工核对",stream=sse)
        probe("not-found","F105","人工核对",stream=sse)
        probe("hidden","N101",None,scene="",stream=sse)
        probe("owner","N101","已完成复核",actor="curator",scene="",stream=sse)
        probe("wrong","S100",None,stream=sse)
        probe("multi","F100和工单F101",None,stream=sse)
        probe("historical","F100",None,stream=sse,more={"asOf":"2020-01-01T00:00:00Z"})
    room=send("conversations",{})[0]["conversationId"]
    same=dict(conversationId=room,requestId=str(uuid.uuid4()))
    probe("old","F101","正在排队",more=same)
    flip("WAITING","BOOKED")
    try:
        probe("same-request-new-status","F101","已预约",more=same)
        probe("sse-current","F101","已预约",stream=True)
    finally:
        flip("BOOKED","WAITING")
    probe("restored","F101","正在排队",more=same)
    history=send("conversations/"+room+"/messages",None)[0]
    saved=json.dumps(history,ensure_ascii=False)
    assert "已预约" not in saved and "正在排队" not in saved and "两小时" in saved
    print(json.dumps(dict(key="no-stale-history",ok=True)))


if __name__=="__main__":
    run()
