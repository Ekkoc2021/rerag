"""Locked-build transfer check. Two new intents together per subject, never used as a pair before."""
import hashlib
import json
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.request import Request, urlopen

from freeze52 import MODEL
from run51 import run

ROOT = Path(__file__).parent
INPUT = ROOT / "transfer52.jsonl"
DIGEST = ROOT / "transfer52.sha256"
PROMPT = """为一线客服编写一个自然口语问题。逐字保留虚构业务名。
同时且仅询问给定的两个事项，不能自行添加条件、金额、单位、答复、人物或具体情节。
询问公开业务规则，不问个人当前记录。仅输出 JSON，唯一字段 question 为一个字符串。"""


def phrase(job):
    name, fields = job
    key = Path("/etc/rerag/demo/lab.chat.key").read_text().strip()
    payload = dict(model=MODEL, temperature=.65, thinking={"type": "disabled"}, max_tokens=280,
                   response_format={"type": "json_object"}, messages=[
                       dict(role="system", content=PROMPT),
                       dict(role="user", content=json.dumps(job, ensure_ascii=False))])
    for _ in range(3):
        request = Request("https://api.deepseek.com/v1/chat/completions", json.dumps(payload).encode(),
                          {"Authorization": "Bearer " + key, "Content-Type": "application/json"})
        with urlopen(request, timeout=45) as response:
            text = json.load(response)["choices"][0]["message"]["content"]
        q = json.loads(text)["question"]
        if isinstance(q, str) and name in q and 8 < len(q) <= 160 and "\n" not in q:
            return q
    raise RuntimeError("Invalid question")


def freeze():
    if INPUT.exists() or DIGEST.exists():
        raise SystemExit("Use a fresh folder; do not overwrite the first draw.")
    jobs, tasks = [], []
    for folder in (ROOT, ROOT / "confirm"):
        manifest = json.loads((folder / "freeze52.json").read_text())
        raw = (folder / "docs52.jsonl").read_bytes()
        assert hashlib.sha256(raw).hexdigest() == manifest["docs52.jsonl"]
        for line in raw.splitlines():
            doc = json.loads(line)
            lines = doc["content"].splitlines()
            name = lines[0].removeprefix("# ")
            # Neither of the previous triples contains both of these facts.
            facts = [s.split("】", 1)[1].removesuffix("。").split("：", 1)
                     for s in lines if s.startswith("【")][2:]
            assert len(facts) == 2
            fields, expected = map(list, zip(*facts))
            jobs.append((name, fields))
            tasks.append(dict(id=f"W{len(tasks)+1:02}", doc=doc["documentId"], fields=fields,
                              expected=expected, unsupported=False))
    with ThreadPoolExecutor(max_workers=3) as pool:
        for case, query in zip(tasks, pool.map(phrase, jobs)):
            case["question"] = query
    raw = "".join(json.dumps(task, ensure_ascii=False) + "\n" for task in tasks).encode()
    assert len({case["question"] for case in tasks}) == 18
    with INPUT.open("xb") as file:
        file.write(raw)
    DIGEST.write_text(hashlib.sha256(raw).hexdigest() + "  transfer52.jsonl\n")


def jobs():
    raw = INPUT.read_bytes()
    assert hashlib.sha256(raw).hexdigest() == DIGEST.read_text().split()[0]
    for line in raw.splitlines():
        case = json.loads(line)
        for arm in ("RERAG", "ADVANCED"):
            stream = bool(int(case["id"][1:]) % 2) ^ (arm == "ADVANCED")
            yield case, arm, stream


if __name__ == "__main__":
    if sys.argv[1] == "freeze":
        freeze()
    elif sys.argv[1] == "test":
        with ThreadPoolExecutor(max_workers=3) as pool:
            for row in pool.map(run, jobs()):
                print(json.dumps(row, ensure_ascii=False), flush=True)
