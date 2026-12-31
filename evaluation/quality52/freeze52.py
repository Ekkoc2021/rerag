"""One-time generation on the primary lab. Only field names and synthetic subjects leave the host."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.request import Request, urlopen
import hashlib, json, random, time

ROOT = Path(__file__).parent
MODEL = "deepseek-v4-flash"
INSTRUCTIONS = """你是电信客服验证人员。下面是虚构业务名和四个提问任务，每行任务各写一句真实用户会问的话。
四个问题都必须逐字包含完整业务名，每个问题都要且只要问该任务列出的全部事项。顺序可打乱。
把每个事项意译成日常口语，避免照抄字段。不引入额外事项、数值、人物、业务名或前提，不代入答案。
有的事项可能无资料，不要猜，正常地问。不要把问题编号或事项编号写进句子。
仅返回 JSON 对象 {"questions":["...","...","...","..."]}。"""


def prepare():
    topic = ""
    for line in (ROOT/"catalog.txt").read_text("utf8").splitlines():
        if "|" not in line:
            topic=line
            continue
        subject,*facts,missing=line.split("|")
        assert len(facts)==4
        labels,answers=zip(*(fact.split("=",1) for fact in facts))
        yield topic,subject,list(labels)+[missing],answers


def compose(job):
    subject,prompts=job
    key=Path("/etc/rerag/demo/lab.chat.key").read_text().strip()
    request=dict(model=MODEL,temperature=.88,thinking={"type":"disabled"},max_tokens=900,
                 response_format={"type":"json_object"},messages=[
                     dict(role="system",content=INSTRUCTIONS),
                     dict(role="user",content=json.dumps(dict(subject=subject,tasks=prompts),ensure_ascii=False))])
    for attempt in range(4):
        try:
            req=Request("https://api.deepseek.com/v1/chat/completions",json.dumps(request).encode(),
                        {"Authorization":"Bearer "+key,"Content-Type":"application/json"})
            with urlopen(req,timeout=55) as response:
                value=json.load(response)["choices"][0]["message"]["content"]
            questions=json.loads(value)["questions"]
            if len(set(questions))==len(questions)==4 and all(
                subject in q and 8<len(q)<=160 and "\n" not in q for q in questions
            ):
                return questions
        except Exception:
            pass
        time.sleep(1+attempt)
    raise RuntimeError("question author unavailable or malformed result")


def main(batch):
    prefix, offset, size, seed = {"first": ("U", 0, 12, 520611), "confirm": ("V", 12, 6, 520612),
                                  "locked": ("X", 18, 12, 520613)}[batch]
    if any((ROOT/name).exists() for name in ("freeze52.json","blind52.jsonl","docs52.jsonl")):
        raise SystemExit("use an empty directory; keep the first draw")
    rng=random.Random(seed)
    items=list(prepare())
    assert len(items)==size
    plan=[]
    for i in range(len(items)):
        a,b,c,d=0,1,*rng.sample([2,3],2)
        plan.append([[a],[b],[a,b,c],[4] if i%2==0 else [d,4]])
    jobs=[(row[1],[[row[2][j].split("~")[-1] for j in slots] for slots in spec]) for row,spec in zip(items,plan)]
    with ThreadPoolExecutor(max_workers=3) as pool:
        authored=list(pool.map(compose,jobs))
    docs,cases=[],[]
    for i,((scene,subject,names,facts),spec,queries) in enumerate(zip(items,plan,authored),1):
        doc=f"hold52-{i+offset:03}"
        names=[k.split("~")[0] for k in names]
        sections=[f"## {k}\n\n【{subject}】{k}：{v}。" for k,v in zip(names,facts)]
        docs.append(dict(documentId=doc,filename=doc+".md",version=1,dimensions={},
                         content=f"# {subject}\n\n"+"\n\n".join(sections)))
        for slots,q in zip(spec,queries):
            cases.append(dict(id=prefix+f"{len(cases)+1:02}",scene=scene,doc=doc,question=q,
                              fields=[names[j] for j in slots],expected=[facts[j] for j in slots if j!=4],
                              unsupported=4 in slots))
    assert len({r["question"] for r in cases})==4*len(items)
    rng.shuffle(cases)
    hashes={}
    for name,data in [("docs52.jsonl",docs),("blind52.jsonl",cases)]:
        content="".join(json.dumps(r,ensure_ascii=False)+"\n" for r in data).encode()
        with (ROOT/name).open("xb") as out:
            out.write(content)
        hashes[name]=hashlib.sha256(content).hexdigest()
    hashes["catalog.txt"]=hashlib.sha256((ROOT/"catalog.txt").read_bytes()).hexdigest()
    (ROOT/"freeze52.json").write_text(json.dumps(hashes,indent=2)+"\n")
    print(len(cases),hashes)


if __name__=="__main__":
    import sys
    batch = sys.argv[1] if len(sys.argv) == 2 else "first"
    if batch in ("confirm", "locked"):
        INSTRUCTIONS += "严格保留问题里的单位和统计口径，计划额度、实际用量、角色和申请手续绝不可互换。"
    main(batch)
