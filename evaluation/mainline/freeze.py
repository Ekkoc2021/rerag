"""One-way fixture builder. Neither prompts nor gold answers are bundled with Java."""
from pathlib import Path
import json, hashlib, random

base = Path(__file__).parent
documents, tests = [], []
openers = ["客户来电咨询", "请核对", "我要确认", "请查询一下", "工单里提到", "关于", "想了解", "今天遇到"]
uncovered = ["可以获得多少赔偿", "违约金是多少", "有员工折扣吗", "可以承诺免费赠品吗", "可以退款多少钱"]
statuses = [("S100","续约已生效"),("F100","已预约"),("N100","尚未确认恢复")]
for block in (base/"manual.txt").read_text("utf8").strip().split("\n\n"):
    lines = block.splitlines()
    if len(lines) == 6:
        scene = lines.pop(0)
    fields = [x.split("/") for x in lines[0].split("|")]
    assert len(lines) == 5 and len(fields) == 4
    for line in lines[1:]:
        n = len(documents)
        topic, *facts = line.split("|")
        assert len(facts) == 4
        doc = "main46-" + str(n+1).zfill(3)
        parts = [f"## {field[0]}\n\n【{topic}】{field[0]}：{value}。" for field,value in zip(fields,facts)]
        documents.append(dict(documentId=doc,filename=doc+".md",version=1,dimensions={},
                              content=f"# {topic}\n\n"+"\n\n".join(parts)))
        def add(q, kind, slots, extra=None):
            tests.append(dict(id=f"R{len(tests)+1:03d}",scene=scene,doc=doc,kind=kind,question=q+"？",
                              expected=[facts[i] for i in slots],status=extra))
        for i in range(3):
            opener = openers[(n*3+i)%len(openers)]
            name = fields[i][(i+n)%3]
            add(f"{opener}{topic}，{name}", "single",[i])
        j = (n+1)%3
        add(f"{topic}的{fields[j][0]}和{fields[3][0]}分别是什么", "pair",[j,3])
        if n%20==19:
            ref,status = statuses[n//20]
            add(f"{topic}的{fields[0][0]}是什么，同时查一下工单{ref}的当前状态","live",[0],status)
        elif n%2 == 0:
            add(f"{topic}{uncovered[(n//2)%5]}","unsupported",[])
        else:
            add(f"请同时核对{topic}的{fields[2][0]}、{fields[0][0]}以及{fields[3][0]}","triple",[2,0,3])
assert len(tests)==len(set(x["question"] for x in tests))==300
assert len(documents)==60
random.Random(460045).shuffle(tests)
manifest = {}
for name,data in [("documents",documents),("blind",tests)]:
    path=base/(name+".jsonl")
    raw = "".join(json.dumps(x,ensure_ascii=False)+"\n" for x in data).encode()
    if path.exists() and raw!=path.read_bytes():
        raise ValueError("Start a new release instead of overwriting an evaluation.")
    path.write_bytes(raw)
    manifest[path.name]=hashlib.sha256(raw).hexdigest()
(base/"frozen.json").write_bytes((json.dumps(manifest,indent=2)+"\n").encode())
