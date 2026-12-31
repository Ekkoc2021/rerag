"""Run from the restricted validation host. Logs contain no user text or credentials."""
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor, as_completed
from urllib.error import HTTPError
from urllib.request import Request, ProxyHandler, build_opener
import hashlib, json, re, sys, time, unicodedata

BASE = "http://127.0.0.1:18095/api/v1/"
ROOT = Path(__file__).resolve().parent


def rows(filename):
    data = (ROOT/filename).read_bytes()
    digest = json.loads((ROOT/"frozen.json").read_text())[filename]
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("Frozen fixture mismatch")
    return [json.loads(x) for x in data.splitlines()]


def send(route, data, actor="learner", headers=None):
    users = dict(line.split("=",1) for line in Path("/etc/rerag/demo/lab.users").read_text().splitlines() if "=" in line)
    hdr = {"Authorization":"Bearer "+users[actor],"X-User-Id":actor,"Content-Type":"application/json"}
    hdr.update(headers or {})
    client = build_opener(ProxyHandler({}))
    for i in range(4):
        start = time.monotonic()
        try:
            with client.open(Request(BASE+route, None if data is None else json.dumps(data).encode(),hdr),timeout=125) as r:
                if "event-stream" not in r.headers.get("Content-Type",""):
                    return json.load(r),r.headers,round((time.monotonic()-start)*1000)
                event, deltas, result, steps = "",[],None,[]
                for raw in r:
                    line = raw.decode().strip()
                    if line.startswith("event:"):
                        event=line[6:].strip()
                    if not line.startswith("data:"):
                        continue
                    item=json.loads(line[5:])
                    if event=="delta":
                        deltas.append(item["text"])
                    if event=="final":
                        result = item
                    if event=="stage":
                        steps.append(item.get("stage",""))
                    if event in ("error","fault"):
                        return {"error":item.get("status","SSE_ERROR")},{},round((time.monotonic()-start)*1000)
                if result is None or ''.join(deltas)!=(result["answer"].get("answer") or ""):
                    raise ValueError("Invalid stream")
                return dict(result["answer"],stats=result["stats"],events=steps,steps=result.get("steps")),r.headers,round((time.monotonic()-start)*1000)
        except HTTPError as e:
            if e.code!=429 or i==3:
                return {"error":e.code},{},round((time.monotonic()-start)*1000)
            time.sleep(min(62,int(e.headers.get("Retry-After","5"))+1))


def publish(doc):
    r,_,_=send("knowledge-bases/course/documents",doc,"curator")
    return dict(id=doc["documentId"],chunks=r.get("chunkCount"),error=r.get("error"))


def normal(text):
    return re.sub(r"[\s，。；：:、\[\]]+","",unicodedata.normalize("NFKC",text)).lower()


def test(entry):
    q,stream=entry
    r,h,ms=send("answers/stream" if stream else "answers",dict(question=q["question"],dimensions={}))
    citations=r.get("citations") or []
    cited = [c for c in citations if c["chunkId"].startswith(q["doc"]+":")]
    expected = q["expected"]
    found = [i for i,v in enumerate(expected) if any(normal(v) in normal(c["text"]) for c in cited)]
    supported = [i for i,v in enumerate(expected) if normal(v) in normal(r.get("answer") or "")]
    live = not q["status"] or q["status"] in (r.get("answer") or "")
    outcome=r.get("outcome",r.get("error","MISSING"))
    ok=(outcome=="ANSWER_READY" and len(found)==len(supported)==len(expected) and live and bool(expected)
        or (not expected and outcome=="REFUSED" and r.get("refusalReason")=="NO_EVIDENCE"))
    stats=r.get("stats") or {}
    return dict(id=q["id"],sse=stream,ms=ms,ok=ok,outcome=outcome,reason=r.get("refusalReason"),
                found=found,supported=supported,live=live,refs=[c["chunkId"] for c in cited],
                n=len(citations),cached=r.get("cached"),degraded=r.get("degraded"),
                steps=h.get("X-Rerag-Steps") or r.get("steps") or r.get("events"),first=stats.get("firstDeltaMs"),
                trace=r.get("traceId"))


def main(action,limit=300,workers=3):
    if action=="publish":
        items=rows("documents.jsonl")[:limit]
        run=publish
    else:
        data=rows("blind.jsonl")[:limit]
        items=[(q, bool(int(q["id"][1:])%2) ^ (action=="inverse")) for q in data]
        run=test
    with ThreadPoolExecutor(max_workers=workers) as pool:
        jobs={pool.submit(run,item):item for item in items}
        for job in as_completed(jobs):
            try:
                result=job.result()
            except Exception as ex:
                item=jobs[job]
                result=dict(id=item["documentId"] if action=="publish" else item[0]["id"],error=type(ex).__name__,ok=False)
            print(json.dumps(result, ensure_ascii=False),flush=True)


if __name__=="__main__":
    main(sys.argv[1],*(int(x) for x in sys.argv[2:]))
