"""Exercise the local parser and check lab labels. No network, index or model required."""

import argparse
import hashlib
import json
import re
import sys
from collections import Counter
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
LAB = ROOT / "evaluation" / "lab"
COURSE = ROOT / "docs" / "knowledge"
DEFAULT_DATE = "2026-06-01T00:00:00Z"
sys.path.insert(0, str(ROOT / "rerag-parser"))
from app.chunker import chunk_blocks
from app.parser import Table, parse


def require(condition, message):
    if not condition:
        raise ValueError(message)


def instant(value):
    # Python 3.10 needs an explicit offset for a UTC timestamp.
    if value.endswith("Z"):
        value = value[:-1] + "+00:00"
    time = datetime.fromisoformat(value)
    require(time.utcoffset() is not None, "An offset is required for asOf and validity dates")
    return time


def allowed(doc, case):
    at = instant(case.get("asOf", DEFAULT_DATE))
    return (
        doc["knowledgeSpace"] in case.get("grantedSpaces", ["course"])
        and ("validFrom" not in doc or instant(doc["validFrom"]) <= at)
        and ("validUntil" not in doc or at < instant(doc["validUntil"]))
        and all(doc["dimensions"].get(k) == v for k, v in case.get("dimensions", {}).items())
    )


def collect():
    documents = {}
    for path in sorted(COURSE.glob("ch*/*.md")):
        match = re.fullmatch(r"(ch\d\d)-.+", path.stem)
        if match:
            key = match[1]
            require(key not in documents, f"Duplicate chapter: {key}")
            documents[key] = (path, {"knowledgeSpace": "course", "dimensions": {}})
    expected = {f"ch{i:02d}" for i in range(18) if i not in {6, 9, 12, 15}}
    require(expected == set(documents), f"Chapter mismatch: {sorted(expected ^ documents.keys())}")
    corpus = LAB / "corpus"
    for doc in json.loads((corpus / "manifest.json").read_text("utf-8")):
        key = doc["documentId"]
        require(key not in documents and doc["filename"] == key + ".md", f"Invalid id: {key}")
        path = (corpus / doc["filename"]).resolve()
        require(path.parent == corpus.resolve(), f"Invalid path for {key}")
        documents[key] = (path, doc)
    return documents


def audit(course=False):
    documents = collect()
    totals = {"course": Counter(), "synthetic": Counter()}
    sources, chunks, versions = {}, {}, {}
    for key, (path, meta) in documents.items():
        content = path.read_text("utf-8-sig")
        sources[key] = content.splitlines()
        blocks = parse(path.name, content, course=course and meta["knowledgeSpace"] == "course")
        parts = chunk_blocks(key, blocks)
        require(parts and len({c.chunkId for c in parts}) == len(parts), f"Invalid chunks: {key}")
        chunks[key] = parts
        versions[key] = hashlib.sha256(content.encode()).hexdigest()
        total = totals["course" if meta["knowledgeSpace"] == "course" else "synthetic"]
        total.update(c.chunkType for c in parts)
        if course and key == "ch17":
            total["questions"] = len(
                {
                    h
                    for c in parts
                    if c.chunkType == "QA"
                    for h in c.headingPath
                    if re.match(r"^(?:A\d+-\d+|[BC]\d+)[：:.、]", h)
                }
            )
        fences = re.findall(r"(?m)^ {0,3}(?:\x60{3,}|~{3,})", content)
        require(len(fences) % 2 == 0, f"Unpaired Markdown fence: {key}")
        total.update(
            documents=1,
            chunks=len(parts),
            fenced_blocks=len(fences) // 2,
            tables=sum(isinstance(b, Table) for b in blocks),
            with_front_matter=sum("saved:" in c.text and "source:" in c.text for c in parts),
        )
    questions = (LAB / "cases.jsonl").read_text("utf-8")
    groups, seen, missing, refusal = Counter(), set(), [], Counter()
    for row in questions.splitlines():
        case = json.loads(row)
        cid = case["id"]
        require(
            cid not in seen and case["question"].strip(), f"{cid}: duplicate id or empty question"
        )
        require(cid.startswith("N") == ("refuse" in case), f"{cid}: invalid case type")
        seen.add(cid)
        groups[cid[0]] += 1
        if "refuse" in case:
            reason = case["refuse"]
            require(reason in {"NO_EVIDENCE", "CONFLICT"}, f"{cid}: unknown refusal reason")
            require(
                case["note"] and "answer" not in case and "evidence" not in case,
                f"{cid}: invalid refusal fixture",
            )
            if reason == "CONFLICT":
                require(
                    all(allowed(documents[k][1], case) for k in ("notice-a", "notice-b")),
                    f"{cid}: missing conflicting documents",
                )
            refusal[reason] += 1
            continue
        require(case["answer"].strip() and case["evidence"], f"{cid}: missing label")
        if cid.startswith(("M", "X")):
            require(len(case["evidence"]) >= 2, f"{cid}: needs multiple sources")
        if cid.startswith("X"):
            spaces = {documents[k][1]["knowledgeSpace"] for k in case["evidence"]}
            require(len(spaces) >= 2, f"{cid}: needs multiple spaces")
        for key, needle in case["evidence"].items():
            require(allowed(documents[key][1], case), f"{cid}: {key} is outside the scope")
            lines = [i for i, s in enumerate(sources[key], 1) if needle and needle in s]
            require(len(lines) == 1, f"{cid}: {key} has {len(lines)} matching source lines")
            if not any(needle in c.text and covers(c.sourceAnchor, lines[0]) for c in chunks[key]):
                missing.append({"id": cid, "document": key, "line": lines[0]})
    require(
        groups == {"K": 28, "C": 8, "M": 4, "X": 4, "B": 8, "N": 8},
        f"Fixture groups have changed: {groups}",
    )
    versions["cases"] = hashlib.sha256(questions.encode()).hexdigest()
    versions["metadata"] = hashlib.sha256(
        json.dumps({k: v for k, (_, v) in documents.items()}, sort_keys=True).encode()
    ).hexdigest()
    return {
        **totals,
        "cases": len(seen),
        "groups": groups,
        "refusal_labels": refusal,
        "answerable": len(seen) - sum(refusal.values()),
        "uncovered_cases": len({item["id"] for item in missing}),
        "missing_spans": missing,
        "sha256": versions,
    }


def covers(anchor, target):
    match = re.fullmatch(r"L(\d+)-L(\d+)", anchor)
    return match and int(match[1]) <= target <= int(match[2])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--json", action="store_true", help="print counts, missing spans and hashes"
    )
    parser.add_argument("--strict", action="store_true", help="fail for missing chunk spans")
    parser.add_argument("--course", action="store_true", help="enable course parsing")
    args = parser.parse_args()
    result = audit(args.course)
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2))
    else:
        for key in ("course", "synthetic"):
            print(key, dict(result[key]))
        print(
            f"Cases: {result['cases']} | answerable: {result['answerable']} | "
            f"refusal labels only: {sum(result['refusal_labels'].values())}"
        )
        print(f"Answerable cases with missing chunk spans: {result['uncovered_cases']}")
        for item in result["missing_spans"]:
            print(f"  {item['id']} {item['document']}:L{item['line']}")
    return 1 if args.strict and result["missing_spans"] else 0


if __name__ == "__main__":
    sys.exit(main())
