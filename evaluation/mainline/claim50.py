"""A separate free-form control. Do not conflate it with the extractive cohort."""
from run46 import send
import json

tasks=[
    ("shop","榆港轻享卡是否能保证每月10GB国内流量，月租是多少？",["29","10GB"]),
    ("field","海棠宽带城区报修承诺的回电时限是多少？",["两小时"]),
    ("network","虹桥核心环丢包是否保证二十分钟内恢复？请说明销障条件。",["稳定二十分钟"]),
]
for scene,question,terms in tasks:
    for stream in (False,True):
        r,h,ms=send("answers/stream" if stream else "answers",dict(question=question,dimensions={}),
                    headers={"X-Rerag-Strategy":"ADVANCED"})
        body=r.get("answer") or ""
        print(json.dumps(dict(scene=scene,sse=stream,ms=ms,steps=h.get("X-Rerag-Steps") or r.get("steps"),
              outcome=r.get("outcome",r.get("error")),reason=r.get("refusalReason"),cached=r.get("cached"),
              citations=len(r.get("citations",[])),mentions=all(token in body for token in terms),
              text=body[:400]),ensure_ascii=False),flush=True)
