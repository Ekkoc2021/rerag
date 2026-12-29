"""Paired evidence extraction without an answer key. Save untouched model outputs."""

import json
import random
from pathlib import Path


def jobs(corpus, rankings, arms=("hybrid", "mmr")):
    items = []
    passages = {
        f"{d['id']}-{i}": [d["title"], line]
        for d in corpus["docs"]
        for i, line in enumerate(d["body"], 1)
    }
    for row in rankings:
        for arm in arms:
            ids = row["ranks"][arm][:3]
            context = [
                {"id": i, "title": passages[i][0], "sentence": passages[i][1]}
                for i in ids
            ]
            prompt = (
                "你是业务证据选择员。只根据候选原句作答，标题限定适用范围。若所有子问均有直接答案，只输出必要的最少原句编号的JSON字符串数组，禁止无关编号。如果任何子问缺证据则只输出空数组 []。不解释，不用代码块。问题："
                + row["q"]
                + "\n候选："
                + json.dumps(context, ensure_ascii=False)
            )
            items.append({"key": row["key"], "arm": arm, "ids": ids, "prompt": prompt})
    random.Random(36).shuffle(items)
    return items


def render(text, ids, corpus):
    try:
        selected = json.loads(text)
    except ValueError:
        return "MALFORMED", []
    if (
        not isinstance(selected, list)
        or not all(isinstance(i, str) and i in ids for i in selected)
        or len(set(selected)) != len(selected)
    ):
        return "INVALID", []
    if not selected:
        return "REFUSED", []
    lines = {
        f"{d['id']}-{i}": d["title"] + " · " + s
        for d in corpus["docs"]
        for i, s in enumerate(d["body"], 1)
    }
    return "ANSWER", [f"{lines[i]} [{i}]" for i in selected]


if __name__ == "__main__":
    import sys

    from chat import Chat

    chat = Chat()
    corpus = json.loads(Path("unseen.json").read_text())
    results = [
        json.loads(line)
        for line in Path("records/stage36.jsonl").read_text().splitlines()
    ][1:]
    arms = ("hardHead",) if sys.argv[1:] == ["--explore"] else ("hybrid", "mmr")
    for item in jobs(corpus, results, arms):
        reply = chat.ask(item.pop("prompt"))
        status, lines = render(reply["text"], item["ids"], corpus)
        print(
            json.dumps(
                {**item, **reply, "result": status, "lines": lines}, ensure_ascii=False
            ),
            flush=True,
        )
