"""Position and compression trial. Only synthetic, pre-authorized data."""

import json
import random
import re
from pathlib import Path

# entity, mandatory scope, question, exact value to be extracted
CASES = [
    ("银杏卡", "营业厅", "银杏卡营业厅续费月租是多少", "39元"),
    ("星河宽带", "移机", "星河宽带移机回电时限是什么", "四小时内"),
    ("白塔站", "动力", "白塔站动力告警升级找哪个组", "市电保障组"),
]


SCOPES = {
    "银杏卡": ["线上", "营业厅"],
    "星河宽带": ["新装", "移机"],
    "白塔站": ["动力", "光路"],
}


def route(question, docs):
    entities = [k for k in SCOPES if k in question]
    if len(entities) != 1:
        return "CLARIFY_ENTITY", []
    entity = entities[0]
    scopes = [v for v in SCOPES[entity] if v in question]
    if len(scopes) != 1:
        return "CLARIFY_SCOPE", []
    scope = scopes[0]
    selected = [d for d in docs if entity in d["title"] and scope in d["title"]]
    if not selected:
        return "NO_EVIDENCE", []
    if len(selected) > 1:
        return "CONFLICT", []
    return "READY", selected


def passage(doc):
    return "[" + doc["id"] + "] " + doc["title"] + " " + "".join(doc["body"])


def verify(text, selected):
    try:
        x = json.loads(text)
    except ValueError:
        return "FORMAT"
    if (
        not isinstance(x, dict)
        or not isinstance(x.get("value"), str)
        or not x["value"].strip()
    ):
        return "REFUSED"
    if len(selected) != 1 or x.get("id") != selected[0]["id"]:
        return "CITATION"
    if not any(
        x.get("quote") == s
        and re.search(r"(?<![\d.])" + re.escape(x["value"]) + r"(?![\d.])", s)
        for s in selected[0]["body"]
    ):
        return "UNSUPPORTED"
    return "SUPPORTED"


def typed_verify(text, selected, question):
    """Only accept a complete field from the exact sentence of this authorized page."""
    if len(selected) != 1:
        return "CITATION"
    try:
        answer = json.loads(text)
    except ValueError:
        return "FORMAT"
    if not isinstance(answer, dict) or not isinstance(answer.get("quote"), str):
        return "FORMAT"
    answer["quote"] = answer["quote"].removeprefix(selected[0]["title"] + " ")
    result = verify(json.dumps(answer), selected)
    if result != "SUPPORTED":
        return result
    patterns = {
        "月租": r"标准月租为(\d+元)。",
        "回电时限": r"(.+内)回电。",
        "哪个组": r"超过.+通知(.+组)。",
    }
    choices = [v for k, v in patterns.items() if k in question]
    match = re.fullmatch(choices[0], answer["quote"]) if len(choices) == 1 else None
    return "SUPPORTED" if match and answer["value"] == match[1] else "FIELD_MISMATCH"


def tasks(docs):
    rng = random.Random(310)
    pairs = []
    for _, _, q, _ in CASES:
        _, [target] = route(q, docs)
        others = [x for x in docs if x != target]
        for pos in [0, 6, 11]:
            data = others.copy()
            data.insert(pos, target)
            for arm in ["full", "extract"]:
                visible = data if arm == "full" else [target]
                context = "\n".join(passage(d) for d in visible)
                prompt = (
                    "仅按资料抽取问题要求的单个值，金额带单位，组名不带动作，时限保留“内”。请仅给JSON对象，键为value、id（不含方括号）、quote（含句号的原文整句，不带标题）。缺证据输出{}。\n"
                    + context
                    + "\n问题："
                    + q
                )
                pairs.append(
                    {
                        "q": q,
                        "pos": pos,
                        "arm": arm,
                        "docs": [d["id"] for d in visible],
                        "prompt": prompt,
                    }
                )
    rng.shuffle(pairs)
    return pairs


def checks(docs):
    entity, scope, q, _ = CASES[0]
    state, selected = route(q, docs)
    assert state == "READY"
    for question, available, expected in [
        (q.replace(entity, ""), docs, "CLARIFY_ENTITY"),
        (q.replace(scope, ""), docs, "CLARIFY_SCOPE"),
        (q, [], "NO_EVIDENCE"),
        (q, selected * 2, "CONFLICT"),
    ]:
        assert route(question, available) == (expected, [])
    quote = selected[0]["body"][0]
    item = {"id": selected[0]["id"], "quote": quote, "value": "39元"}
    for mutation, expected in [
        ({}, "SUPPORTED"),
        ({"id": "A1"}, "CITATION"),
        ({"value": "29元"}, "UNSUPPORTED"),
        ({"quote": "月租39元。"}, "UNSUPPORTED"),
        ({"value": "9元"}, "UNSUPPORTED"),
    ]:
        assert verify(json.dumps({**item, **mutation}), selected) == expected, mutation
    assert verify("{}", selected) == "REFUSED"
    assert verify("bad", selected) == "FORMAT"
    for extra in [
        {"quote": "其他标题 " + quote},
        {"value": "39"},
        {"value": "9元"},
        {"id": "A1"},
        {"value": "15GB", "quote": selected[0]["body"][1]},
        {"quote": None},
    ]:
        assert typed_verify(json.dumps({**item, **extra}), selected, q) != "SUPPORTED"
    item["quote"] = selected[0]["title"] + " " + quote
    assert typed_verify(json.dumps(item), selected, q) == "SUPPORTED"


if __name__ == "__main__":
    from chat import Chat

    docs = json.loads(Path("school.json").read_text())["docs"]
    checks(docs)
    chat = Chat()
    for job in tasks(docs):
        prompt = job.pop("prompt")
        print(json.dumps({**job, **chat.ask(prompt)}, ensure_ascii=False), flush=True)
