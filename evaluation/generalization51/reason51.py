"""Diagnose the original immutable JAR via its SSE metadata, never log rejected drafts."""
import json
from run46 import send
from run51 import regressions

for case,q,_,_ in regressions()[2:]:
    r,h,ms=send("answers/stream",dict(question=q,dimensions={}),headers={"X-Rerag-Strategy":"ADVANCED"})
    stats=r.get("stats") or {}
    print(json.dumps(dict(id=case,ms=ms,outcome=r.get("outcome"),steps=r.get("steps"),
                          verified=stats.get("verification"),cached=r.get("cached"),trace=r.get("traceId"))))
