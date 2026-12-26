"""Locate lost evidence using local document hashes. No access to the model or lab is required."""

import argparse
import hashlib
import json
from collections import Counter
from pathlib import Path

from check_knowledge import chunk_blocks, collect, parse
from lab import LAB, cases, course_text


def local_chunks():
    corpus = collect()
    manifest = json.loads((LAB / "published.json").read_text("utf8"))
    entries = {}
    for key, (file, meta) in corpus.items():
        content = course_text(file.read_text("utf-8-sig"))
        doc = dict(
            meta,
            documentId=key,
            filename=file.name,
            version=meta.get("version", 1),
            trustLevel="OFFICIAL",
            content=content,
        )
        digest = hashlib.sha256(json.dumps(doc, sort_keys=True).encode()).hexdigest()
        if digest != manifest[key]["hash"]:
            raise ValueError(f"Manifest mismatch: {key}")
        blocks = parse(file.name, content, course=meta["knowledgeSpace"] == "course")
        for c in chunk_blocks(key, blocks):
            entries[f"{key}:{c.chunkId}@{doc['version']}"] = (key, c.text)
    return entries


def matches(items, gold, entries):
    found = set()
    for item in items:
        if item not in entries:
            raise ValueError("A candidate does not match the lab manifest")
        key, text = entries[item]
        if key in gold and gold[key] in text:
            found.add(key)
    return sorted(found)


def stage(row, gold, entries):
    if "error" in row:
        return {"stage": "request_error"}
    data = row["diagnostic"]
    if not gold:
        return {"stage": "refusal_match" if row["refusalMatch"] else "refusal_mismatch"}
    retrieved = [i for sub in data["steps"] for i in sub["candidates"]]
    groups = {"retrieved": retrieved, "eligible": data["eligible"], "cited": data["citations"]}
    found = {key: matches(items, gold, entries) for key, items in groups.items()}
    # The graph reports its final plan, so this is final-round coverage.
    if len(found["retrieved"]) < len(gold):
        loss = "retrieval"
    elif (
        not data["eligible"]
        and data["steps"]
        and all(sub["assessment"] == "Sufficient" for sub in data["steps"])
    ):
        # An early instrumentation build exposed post-finalization citations here.
        # Never interpret a missing pre-generation snapshot as assessment loss.
        loss = "eligible_unavailable"
    elif len(found["eligible"]) < len(gold):
        loss = "assessment"
    elif data["verification"] != "NONE":
        loss = "verification"
    elif len(found["cited"]) < len(gold):
        loss = "generation_or_citation"
    else:
        loss = "complete"
    return {
        "stage": loss,
        **found,
        "targetDocs": [s["document"] for s in data["steps"]],
        "verification": data["verification"],
        "reason": row["reason"],
    }


def analyze(path):
    entries = local_chunks()
    source = {c["id"]: c.get("evidence", {}) for c in cases([])}
    records = {}
    for line in path.read_text("utf8").splitlines():
        row = json.loads(line)
        key = row["id"]
        if key in records:
            raise ValueError(f"Duplicate item {key}")
        records[key] = stage(row, source[key], entries)
    if not records:
        raise ValueError("No cases")
    return {"lastRound": Counter(v["stage"] for v in records.values()), "cases": records}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    print(json.dumps(analyze(parser.parse_args().input), ensure_ascii=False, indent=2))
