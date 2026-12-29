"""Retrieve paths from colored diagram pixels and OCR, without a source graph."""

import csv
import json
import sys
from itertools import product
from pathlib import Path

import numpy as np
from PIL import Image


def components(mask):
    points = set(zip(*np.where(mask), strict=True))
    while points:
        todo = [points.pop()]
        region = []
        while todo:
            y, x = todo.pop()
            region.append((int(x), int(y)))
            for neighbor in ((y + 1, x), (y - 1, x), (y, x + 1), (y, x - 1)):
                if neighbor in points:
                    points.remove(neighbor)
                    todo.append(neighbor)
        if len(region) > 80:
            yield region


def bounds(region):
    x, y = zip(*region, strict=True)
    return min(x), min(y), max(x), max(y)


def inside(box, x, y, pad=0):
    a, b, c, d = box
    return a - pad <= x <= c + pad and b - pad <= y <= d + pad


def extract(file, clean):
    r, g, b = np.asarray(Image.open(file)).transpose(2, 0, 1)
    boxes = sorted(bounds(part) for part in components((r < 50) & (b > 100) & (g > 70)))
    wires = list(components((r > 140) & (b < 80) & (g < 100)))
    labels = {}
    words = []
    with file.with_suffix(".clean" if clean else ".tsv").open() as f:
        for row in csv.DictReader(f, delimiter="\t"):
            label = row["text"]
            if not label or row["level"] != "5":
                continue
            words.append(label)
            left, top, w, h = [int(row[k]) for k in ("left", "top", "width", "height")]
            for box in boxes:
                if (
                    inside(box, left + w / 2, top + h / 2)
                    and len(label) == 4
                    and label.isdecimal()
                    and float(row["conf"]) >= 50
                ):
                    labels.setdefault(box, []).append(label)
    page = {"page": file.stem, "words": words, "boxes": boxes}
    if (
        len(boxes) != 6
        or len(set(words)) != 6
        or any(len(labels.get(box, [])) != 1 for box in boxes)
    ):
        return {**page, "reason": "OCR"}
    nodes = {labels[x][0]: x for x in boxes}
    edges = []
    for part in wires:
        linked = [
            name
            for name, box in nodes.items()
            if any(inside(box, x, y, 3) for x, y in part)
        ]
        if len(linked) != 2:
            return {**page, "reason": "WIRE", "linked": linked, "region": bounds(part)}
        edges.append(linked)
    paths = sorted([[a, b, d] for a, b in edges for c, d in edges if b == c])
    if len(edges) != 4 or len(paths) != 2 or len(set().union(*paths)) != 6:
        return {**page, "reason": "AMBIGUOUS"}
    return {**page, "reason": "OK", "nodes": nodes, "paths": paths}


def recognize():
    pages = []
    for file in sorted(Path("/pages").glob("p*.png")):
        page = extract(file, True)
        pages.append(page)
        print(json.dumps({"raw": extract(file, False)["words"], **page}))
    for path in product(["1001", "1002"], ["3001", "3002"], ["8001", "8002"]):
        # The OCR bag-of-words comparator breaks ties by page ID.
        lexical = sorted(pages, key=lambda p: -len(set(path) & set(p["words"])))
        hits = [x["page"] for x in pages if list(path) in x.get("paths", [])]
        print(json.dumps({"query": path, "text": lexical[0]["page"], "visual": hits}))


if __name__ == "__main__":
    if len(sys.argv) > 1:
        # Discard colored grid and wiring pixels before the second OCR pass.
        pixels = np.asarray(Image.open(sys.argv[1]))
        Image.fromarray(
            np.where(pixels.max(axis=2) < 80, 0, 255).astype(np.uint8)
        ).save(sys.stdout.buffer, "PPM")
    else:
        recognize()
