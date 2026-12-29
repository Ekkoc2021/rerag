"""Read native PDF text and ruled tables. Use local OCR for scans when enabled."""

import re
from bisect import bisect_right
from collections import Counter
from dataclasses import replace
from io import BytesIO
from itertools import pairwise

import pdfplumber
from pdfminer.pdfexceptions import PDFException
from pdfplumber.utils.exceptions import MalformedPDFException, PdfminerException

from .chunker import ChunkLimitExceeded, chunk_blocks
from .ocr import OcrError, Reader, read_image
from .parser import Heading, Paragraph, Table, mark_table_labels

HEADING_SIZE = 14.0
MAX_PAGES = 100
MAX_GLYPHS = 500_000
MAX_PAGE_EDGES = 1_000
MAX_TABLES = 128
# A page mostly covered by images with almost no selectable text is treated as a
# scanned page and fails the request instead of silently dropping its body.
IMAGE_COVERED = 0.5
SCAN_TEXT_CHARS = 200


class InvalidPDF(ValueError):
    pass


def line_events(chars):
    """Cluster glyphs by top position (3 pt), then read each line left to right."""
    group = []
    for char in sorted(chars, key=lambda c: (c["top"], c["x0"])):
        if group and char["top"] - group[0]["top"] > 3:
            yield make_line(group)
            group = []
        group.append(char)
    if group:
        yield make_line(group)


def make_line(group):
    parts = []
    right = None
    for char in sorted(group, key=lambda c: c["x0"]):
        if right is not None and char["x0"] - right > 2:
            parts.append(" ")
        parts.append(char["text"])
        right = char["x1"]
    style = Counter(
        (round(c["size"], 1), "bold" in c["fontname"].lower()) for c in group if c["text"].strip()
    )
    size, bold = style.most_common(1)[0][0] if style else (0, False)
    return group[0]["top"], min(c["x0"] for c in group), ("".join(parts).strip(), size, bold)


def consumed(chars, table):
    """Glyphs pdfplumber would place into a non-empty cell (same midpoint rule)."""
    used = set()
    for row in table.rows:
        for cell in row.cells:
            if cell is None:
                continue
            x0, top, x1, bottom = cell
            for char in chars:
                v_mid = (char["top"] + char["bottom"]) / 2
                h_mid = (char["x0"] + char["x1"]) / 2
                if x0 <= h_mid < x1 and top <= v_mid < bottom:
                    used.add(id(char))
    return used


def events(page):
    if len(page.edges) > MAX_PAGE_EDGES:
        raise ChunkLimitExceeded("PDF page has too many drawing edges")
    tables = page.find_tables({"vertical_strategy": "lines", "horizontal_strategy": "lines"})
    if len(tables) > MAX_TABLES:
        raise ChunkLimitExceeded("PDF page has too many tables")
    chars = page.chars
    result = []
    used: set[int] = set()
    for table in tables:
        grid = table.extract()
        if not grid:
            continue
        rows = [tuple((cell or "").strip() for cell in row) for row in grid]
        used.update(consumed(chars, table))
        result.append((table.bbox[1], table.bbox[0], rows))
    # Chars inside the table bbox but outside every real cell (stair steps, gaps)
    # stay in the text stream, so prose in a table gap survives exactly once.
    chars = [c for c in chars if id(c) not in used]
    result.extend(line_events(chars))
    return sorted(result, key=lambda item: item[:2])


def read_page(page, offset, threshold, sizes):
    blocks = []
    pending = []
    line = offset
    last_top = None

    def flush():
        if pending:
            blocks.append(Paragraph(line - len(pending) + 1, "\n".join(pending)))
            pending.clear()

    for top, _, item in events(page):
        if isinstance(item, list):
            flush()
            mark_table_labels(blocks)
            blocks.append(Table(line + 1, item[0], item[1:], has_separator=False))
            line += len(item)
            last_top = None
            continue
        text, size, bold = item
        if not text:
            continue
        if size >= threshold or bold:
            flush()
            sizes.add(size)
            blocks.append(Heading(line + 1, size, text))
        else:
            if last_top is not None and top - last_top > size * 1.8:
                flush()
            pending.append(text)
        last_top = top
        line += 1
    flush()
    return blocks, line


def image_coverage(images, width, height):
    """Union of image rectangles clipped to the page, as a fraction of page area."""
    rects = []
    for im in images:
        x0, y0 = max(0.0, im["x0"]), max(0.0, im["top"])
        x1, y1 = min(width, im["x1"]), min(height, im["bottom"])
        if x1 > x0 and y1 > y0:
            rects.append((x0, y0, x1, y1))
    xs = sorted({x for rect in rects for x in (rect[0], rect[2])})
    area = 0.0
    for left, right in pairwise(xs):
        spans = sorted((r[1], r[3]) for r in rects if r[0] <= left and r[2] >= right)
        if not spans:
            continue
        lo, hi = spans[0]
        for a, b in spans[1:]:
            if a > hi:
                area += (right - left) * (hi - lo)
                lo, hi = a, b
            else:
                hi = max(hi, b)
        area += (right - left) * (hi - lo)
    return area / (width * height)


def chunk_pdf(document_id: str, data: bytes, *, heading_size: float = HEADING_SIZE):
    if not data.startswith(b"%PDF-"):
        raise InvalidPDF("Invalid PDF signature")
    blocks = []
    starts = []
    scans = {}
    reader = Reader()
    sizes = set()
    offset = glyphs = 0
    try:
        with pdfplumber.open(BytesIO(data)) as pdf:
            if len(pdf.pages) > MAX_PAGES:
                raise ChunkLimitExceeded("PDF exceeds the page limit")
            for page in pdf.pages:
                starts.append(offset + 1)
                glyphs += len(page.chars)
                if glyphs > MAX_GLYPHS:
                    raise ChunkLimitExceeded("PDF exceeds the extracted character limit")
                width, height = float(page.width), float(page.height)
                if width <= 0 or height <= 0:
                    raise InvalidPDF(f"Page {len(starts)} has an invalid page size")
                coverage = image_coverage(page.images, width, height)
                selectable = sum(1 for c in page.chars if c["text"].strip())
                if page.images and (
                    not selectable or (coverage >= IMAGE_COVERED and selectable < SCAN_TEXT_CHARS)
                ):
                    try:
                        scan = reader.pdf(page, len(starts))
                    except OcrError as exc:
                        raise InvalidPDF(
                            f"Page {len(starts)} ({coverage:.0%}, {selectable} selectable characters): {exc}"
                        ) from exc
                    scans[len(starts)] = scan.confidence
                    text = "\n".join(scan.lines)
                    glyphs += len(text)
                    if glyphs > MAX_GLYPHS:
                        raise ChunkLimitExceeded("PDF exceeds the extracted character limit")
                    items = [Paragraph(offset + 1, text)]
                    offset += len(scan.lines)
                else:
                    items, offset = read_page(page, offset, heading_size, sizes)
                blocks.extend(items)
                page.close()
    except (ChunkLimitExceeded, InvalidPDF):
        raise
    except (
        MalformedPDFException,
        PdfminerException,
        PDFException,
        ValueError,
        TypeError,
        KeyError,
        IndexError,
        OverflowError,
        RecursionError,
        OSError,
    ) as exc:
        raise InvalidPDF("Unreadable or encrypted PDF") from exc
    if not blocks:
        raise InvalidPDF("No extractable PDF text")
    # Rank heading sizes across the document so later, larger titles get the right level.
    levels = {size: i for i, size in enumerate(sorted(sizes, reverse=True), 1)}
    blocks = [
        Heading(b.line, levels[b.level], b.title) if isinstance(b, Heading) else b for b in blocks
    ]
    # A heading-only PDF (title page, TOC) still yields citable anchored chunks
    # instead of an empty, silently "complete" result.
    if all(isinstance(b, Heading) for b in blocks):
        blocks = [item for b in blocks for item in (b, Paragraph(b.line, b.title))]

    def page_line(n):
        page = bisect_right(starts, n)
        return page, n - starts[page - 1] + 1

    chunks = chunk_blocks(document_id, blocks, page_line=page_line)
    return [mark_scan(c, scans) for c in chunks]


def mark_scan(chunk, scores):
    match = re.match(r"p(\d+)-", chunk.sourceAnchor)
    page = int(match[1]) if match else None
    if page not in scores:
        return chunk
    return replace(chunk, sourceAnchor=f"{chunk.sourceAnchor}@ocr-{scores[page]}")


def chunk_image(document_id, data, extension):
    scan = read_image(data, extension)
    blocks = [Paragraph(1, "\n".join(scan.lines))]
    chunks = chunk_blocks(document_id, blocks, page_line=lambda line: (1, line))
    return [mark_scan(c, {1: scan.confidence}) for c in chunks]
