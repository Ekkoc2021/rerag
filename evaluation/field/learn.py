"""Compare frozen BGE, a trained residual query head, and a pairwise linear reranker."""

import numpy as np
from search import Encoder, Index, emit, order, read, unit

FEATURES = ["heading", "lexTitle", "late", "raw", "bm25"]


def features(s):
    # Column-wise, query-local, bounded to [0,1]. No labels or fitted test statistics.
    x = np.stack([s[k] for k in FEATURES], axis=1)
    return (x - x.min(0)) / np.maximum(np.ptp(x, axis=0), 1e-9)


def pairs(index, encoded, labels, hard):
    rng = np.random.default_rng(33)
    for key, (q, s) in encoded.items():
        if key not in labels:
            continue
        positives = [index.ids.index(x) for x in labels[key]]
        options = [i for i in order(s["heading"]) if i not in positives]
        x = features(s)
        for i in positives:
            j = options[0] if hard else rng.choice(options)
            yield (
                key,
                q,
                index.ids[i],
                index.ids[j],
                index.heading[i] - index.heading[j],
                x[i] - x[j],
            )


def train(examples):
    keys, q, pos, neg, diff, delta = zip(*examples, strict=True)
    support = np.stack(q)
    diff = np.stack(diff)
    # Fit q' = q + (q S^T) A. The residual has rank <= number of training queries.
    sim = support @ support.T
    a = np.zeros_like(support)
    w = np.zeros(len(FEATURES))
    delta = np.stack(delta)
    curve = []
    for step in range(61):
        gap = ((support + sim @ a) * diff).sum(1)
        hinge = np.maximum(0.08 - gap, 0)
        z = delta @ w
        if step % 10 == 0:
            curve.append([step, float(hinge.mean()), float(np.logaddexp(0, -z).mean())])
        if step == 60:
            break
        a += 0.04 * (sim.T @ ((hinge > 0)[:, None] * diff) / len(keys) - 0.02 * a)
        w += 0.4 * (delta.T @ (1 / (1 + np.exp(z))) / len(keys) - 0.02 * w)
    evidence = [(k, p, n) for k, p, n in zip(keys, pos, neg, strict=True)]
    return (
        support,
        a,
        w,
        {
            "examples": evidence,
            "loss": curve,
            "weights": w.tolist(),
            "headNorm": float(np.linalg.norm(a)),
        },
    )


def predict(index, encoded, models):
    for key, (q, s) in encoded.items():
        pool = order(s["titleMix"])[:12]
        scores = {"frozen": s["heading"], "fusion": s["titleMix"]}
        for name, (support, a, w, _) in models.items():
            adapted = unit(q + (q @ support.T) @ a)
            scores[name + "Head"] = index.heading @ adapted
            reranked = np.full(len(index.ids), -1e9)
            reranked[pool] = features(s)[pool] @ w
            scores[name + "Rank"] = reranked
        yield {
            "key": key,
            "pool": [index.ids[i] for i in pool],
            "ranks": {
                k: [index.ids[i] for i in order(v)[:5]] for k, v in scores.items()
            },
        }


def fit(encoder):
    data = read("school")
    labels = read("train")
    train_index = Index(data["docs"][:6], encoder)
    encoded = {
        x["key"]: train_index.query(x["q"])
        for x in data["queries"]
        if x["key"] in labels
    }
    return {
        name: train(list(pairs(train_index, encoded, labels, hard)))
        for name, hard in [("random", False), ("hard", True)]
    }


if __name__ == "__main__":
    encoder = Encoder()
    models = fit(encoder)
    emit(features=FEATURES, models={k: m[3] for k, m in models.items()})
    data = read("school")
    index = Index(data["docs"], encoder)
    labels = read("train")
    encoded = {
        x["key"]: index.query(x["q"]) for x in data["queries"] if x["key"] not in labels
    }
    for r in predict(index, encoded, models):
        emit(**r)
