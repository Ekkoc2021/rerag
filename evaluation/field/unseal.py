"""This container receives only the new questions and documents, never their answer key."""

import hashlib
from pathlib import Path

from learn import fit, predict
from search import Encoder, Index, emit, rank, read


def digest(file):
    return hashlib.sha256(Path(file).read_bytes().replace(b"\r\n", b"\n")).hexdigest()


def main():
    if Path("unseen.labels.json").exists():
        raise ValueError("Keep the answer key offline")
    corpus = read("unseen")
    encoder = Encoder()
    models = fit(encoder)
    index = Index(corpus["docs"], encoder)
    emit(
        ids=index.ids,
        sha={
            f: digest(f)
            for f in (
                "unseen.json",
                "train.json",
                "school.json",
                "learn.py",
                "search.py",
                "unseal.py",
            )
        },
    )
    for item in corpus["queries"]:
        r = rank(index, item)
        more = next(predict(index, {item["key"]: index.query(item["q"])}, models))
        assert r["pool"] == more["pool"]
        r["ranks"].update(more["ranks"])
        emit(**r)


if __name__ == "__main__":
    main()
