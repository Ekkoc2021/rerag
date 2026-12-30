"""Train only on A/B/C. Pairwise logistic loss over a diagonal query adapter and five shared features."""
import json
import hashlib
import random
import re
from pathlib import Path
import numpy as np
from encoder import Encoder


def load(name):
    return json.loads(Path(name + ".json").read_text("utf8"))


def terms(text):
    return set(re.findall(r"[a-z0-9]+|[\u4e00-\u9fff]", text.lower()))


def train(pairs):
    matrix = np.stack(pairs)
    weights = np.zeros(matrix.shape[1])
    losses = []
    for epoch in range(161):
        scores = matrix @ weights
        if epoch % 20 == 0:
            losses.append(float(np.logaddexp(0, -scores).mean()))
        if epoch == 160:
            break
        gradient = -matrix.T @ (1 / (1 + np.exp(scores))) / len(pairs)
        weights -= .8 * (gradient + .008 * weights)
    return dict(weights=weights.round(9).tolist(), loss=losses)


def run():
    model = Encoder()
    pages = load("pages")
    book = load("school")
    labels = load("school.labels")
    docs = {}
    for page in pages:
        if page["id"] not in {"A1", "A2", "B1", "B2", "C1", "C2"}:
            continue
        late = model.encode([page["title"], *page["body"]])[1:]
        for i, text in enumerate(page["body"]):
            enriched = " ".join([page["title"], page["context"][i], text])
            docs[page["id"] + "-" + str(i + 1)] = (
                np.asarray(late[i]), np.asarray(model.encode([text])[0]),
                np.asarray(model.encode([enriched])[0]), page["title"], text, enriched)
    assert len(docs) == 18
    rng = random.Random(43)
    pairs = {"random": [], "hard": []}
    journal = []
    for item in book["queries"]:
        positives = labels[item["key"]]
        if not positives or not set(positives) <= docs.keys():
            continue
        q = np.asarray(model.encode([item["q"]])[0])
        query = terms(item["q"])

        def coverage(text):
            return len(query & terms(text)) / len(query)

        features, baseline = {}, {}
        for key, (late, raw, context, title, text, enriched) in docs.items():
            if key[0] != positives[0][0]:
                continue
            features[key] = np.r_[q @ raw, q @ context, coverage(title), coverage(text),
                                  coverage(enriched), (q * late) * 8]
            baseline[key] = .55 * (q @ late) + .45 * coverage(enriched)
        negatives = [key for key in baseline if key not in positives]
        for positive in positives:
            hard = max(negatives, key=baseline.get)
            easy = rng.choice(negatives)
            journal.append(dict(query=item["key"], positive=positive, hard=hard, random=easy))
            for name, negative in (("random", easy), ("hard", hard)):
                pairs[name].append(features[positive] - features[negative])
    assert len(journal) == 30
    fit = {name: train(rows) for name, rows in pairs.items()}
    result = dict(model=model.version, version="pairwise-v1", handbook=hashlib.sha256(Path("pages.json").read_bytes()).hexdigest(),
                  random=fit["random"]["weights"], hard=fit["hard"]["weights"])
    Path("out/ranker.json").write_text(json.dumps(result, allow_nan=False, indent=2)+"\n")
    Path("out/mining.json").write_text(json.dumps(dict(pairs=journal,
        loss={name: row["loss"] for name, row in fit.items()}), indent=2)+"\n")


if __name__ == "__main__":
    run()
