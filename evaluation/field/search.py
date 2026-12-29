"""Exact small-corpus retrieval. Only pre-authorized synthetic pages enter this index."""

import json
import re
import time
from collections import Counter
from pathlib import Path

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer


def read(name):
    return json.loads(Path(name + ".json").read_text("utf8"))


def emit(**data):
    print(json.dumps(data, ensure_ascii=False, allow_nan=False), flush=True)


def unit(x):
    return x / np.maximum(np.linalg.norm(x, axis=-1, keepdims=True), 1e-9)


def words(text):
    return Counter(re.findall(r"[a-z0-9]+|[\u4e00-\u9fff]", text.lower()))


def order(values):
    return np.argsort(-np.asarray(values), kind="stable")


def rrf(*lists):
    return sum(1 / (21 + np.argsort(order(scores))) for scores in lists)


def mmr(pool, relevance, similarity, k=5, weight=0.75):
    picked = []
    left = list(pool)
    scale = np.ptp(relevance) or 1
    normalized = (relevance - relevance.min()) / scale
    while left and len(picked) < k:

        def gain(i):
            repeat = max((similarity[i, j] for j in picked), default=0)
            return weight * normalized[i] - (1 - weight) * repeat

        best = max(left, key=gain)
        picked.append(best)
        left.remove(best)
    return picked


class Encoder:
    def __init__(self):
        opt = ort.SessionOptions()
        opt.inter_op_num_threads = opt.intra_op_num_threads = 1
        self.session = ort.InferenceSession(
            "model/model.onnx", opt, providers=["CPUExecutionProvider"]
        )
        self.tok = Tokenizer.from_file("model/tokenizer.json")
        self.tok.no_truncation()

    def tokens(self, text):
        enc = self.tok.encode(text)
        if len(enc.ids) > 512:
            raise ValueError("Split long pages before indexing")
        inputs = {
            "input_ids": enc.ids,
            "attention_mask": enc.attention_mask,
            "token_type_ids": enc.type_ids,
        }
        states = self.session.run(
            None, {k: np.array([v], dtype=np.int64) for k, v in inputs.items()}
        )[0][0]
        return states, enc.offsets

    def cls(self, text):
        return unit(self.tokens(text)[0][0])

    def late(self, page, lo, hi):
        states, offsets = page
        return unit(
            np.stack(
                [
                    row
                    for row, (a, b) in zip(states, offsets, strict=True)
                    if lo <= a < b <= hi
                ]
            ).mean(axis=0)
        )


class Lexical:
    def __init__(self, documents):
        texts = [words(d) for d in documents]
        self.size = len(texts)
        self.length = np.array([sum(x.values()) for x in texts])
        self.postings = {
            w: np.array([d[w] for d in texts]) for w in set().union(*texts)
        }

    def score(self, query):
        result = np.zeros(self.size)
        for term in words(query):
            if term not in self.postings:
                continue
            freq = self.postings[term]
            idf = np.log((self.size + 1) / ((freq > 0).sum() + 0.5))
            result += (
                idf
                * 2.2
                * freq
                / (freq + 1.2 * (0.25 + 0.75 * self.length / self.length.mean()))
            )
        return result


class Index:
    def __init__(self, docs, encoder, backgrounds=None):
        self.encoder = encoder
        self.ids = []
        raw = []
        titles = []
        late = []
        mean = []
        cls = []
        generated = []
        for doc in docs:
            text = doc["title"]
            spans = []
            for line in doc["body"]:
                text += "\n"
                spans.append((len(text), len(text) + len(line)))
                text += line
            page = encoder.tokens(text)
            for i, line in enumerate(doc["body"]):
                self.ids.append(f"{doc['id']}-{i + 1}")
                titles.append(doc["title"] + "\n" + line)
                raw.append(line)
                if backgrounds:
                    generated.append(backgrounds[doc["id"]][i] + "\n" + line)
                states, offsets = encoder.tokens(line)
                cls.append(unit(states[0]))
                mean.append(encoder.late((states, offsets), 0, len(line)))
                late.append(encoder.late(page, *spans[i]))
        self.raw = raw
        self.title = titles
        self.base = np.stack(cls)
        self.heading = np.stack([encoder.cls(t) for t in titles])
        self.mean = np.stack(mean)
        self.late = np.stack(late)
        self.lex = Lexical(raw)
        self.headlex = Lexical(titles)
        if generated:
            self.ctx = np.stack([encoder.cls(t) for t in generated])
            self.ctxlex = Lexical(generated)

    def query(self, q):
        text = "为这个句子生成表示以用于检索相关文章：" + q
        states, offsets = self.encoder.tokens(text)
        cls = unit(states[0])
        mean = self.encoder.late((states, offsets), 0, len(text))
        scores = {
            "raw": self.base @ cls,
            "heading": self.heading @ cls,
            "mean": self.mean @ mean,
            "late": self.late @ mean,
            "bm25": self.lex.score(q),
            "lexTitle": self.headlex.score(q),
        }
        scores["hybrid"] = rrf(scores["raw"], scores["bm25"])
        scores["titleMix"] = rrf(scores["heading"], scores["lexTitle"])
        if hasattr(self, "ctx"):
            scores["context"] = self.ctx @ cls
            scores["lexContext"] = self.ctxlex.score(q)
            scores["contextMix"] = rrf(scores["context"], scores["lexContext"])
        return cls, scores


def rank(index, item):
    now = time.perf_counter()
    _, scores = index.query(item["q"])
    ranks = {name: [index.ids[i] for i in order(v)[:5]] for name, v in scores.items()}
    pool = order(scores["titleMix"])[:12]
    pick = mmr(pool, scores["titleMix"], index.heading @ index.heading.T)
    ranks["mmr"] = [index.ids[i] for i in pick]
    return dict(
        **item,
        ms=round((time.perf_counter() - now) * 1000, 3),
        ranks=ranks,
        pool=[index.ids[i] for i in pool],
        scores={k: v.round(7).tolist() for k, v in scores.items()},
    )


if __name__ == "__main__":
    data = read("school")
    backgrounds = {}
    for line in Path("records/background30.jsonl").read_text().splitlines():
        row = json.loads(line)
        items = json.loads(row["text"].removeprefix("```json").removesuffix("```"))
        if len(items) != 3 or not all(isinstance(x, str) and x for x in items):
            raise ValueError(row["id"])
        backgrounds[row["id"]] = items
    start = time.perf_counter()
    index = Index(data["docs"], Encoder(), backgrounds)
    emit(ids=index.ids, buildMs=round((time.perf_counter() - start) * 1000, 2))
    for item in data["queries"]:
        emit(**rank(index, item))
