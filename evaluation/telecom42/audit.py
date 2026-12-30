"""Offline replay verifier. Never sends requests or reads login credentials."""
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent


def read_lines(name):
    return [json.loads(s) for s in (HERE / name).read_text("utf8").splitlines()]


def summarize(name, expected):
    rows = read_lines(name)
    assert len(rows) == len({r["key"] for r in rows}) == expected
    assert len({(r["version"], r["model"]) for r in rows}) == 1
    for arm in rows[0]["ranking"]:
        misses = []
        for row in rows:
            ids = row["ranking"][arm]
            assert len(ids) == len(set(ids)) == 3
            if not set(row["gold"]) <= set(ids):
                misses.append(row["key"])
        print(name, arm, len(rows) - len(misses), "/", expected, "missed", ",".join(misses))


if __name__ == "__main__":
    assert len(read_lines("backgrounds.jsonl")) == 18
    summarize("s42-unseen.jsonl", 24)
