"""Deterministic source-order chunking; limits count Unicode code points, not model tokens."""

import hashlib
import json
from collections.abc import Callable
from dataclasses import dataclass
from typing import Literal

from .parser import ANSWER, QUESTION, Block, Code, Heading, Interview, Paragraph, Table, TableLabel

MAX_CHARS = 500
# Budget units: one per Unicode code point of final text and heading path, plus
# 128 per emitted record. This is an expansion guard, not serialized byte size.
MAX_OUTPUT_CHARS = 8 * 1024 * 1024


class ChunkLimitExceeded(ValueError):
    pass


SHORT_SECTION_CHARS = 80
Kind = Literal["PARAGRAPH", "TABLE_ROW", "TABLE_HEADER", "QA", "CODE"]


@dataclass(frozen=True)
class Chunk:
    chunkId: str
    ordinal: int
    headingPath: tuple[str, ...]
    chunkType: Kind
    text: str
    sourceAnchor: str


@dataclass
class Piece:
    kind: Kind
    path: tuple[str, ...]
    text: str
    start: int
    end: int


def prose(block: Paragraph, path: tuple[str, ...], limit: int):
    line = block.line
    for i in range(0, len(block.text), limit):
        part = block.text[i : i + limit]
        yield Piece("PARAGRAPH", path, part, line, line + part[:-1].count("\n"))
        line += part.count("\n")


def code_parts(block: Code, path, limit):
    offset = 0
    line = block.line
    while offset < len(block.text):
        end = min(offset + limit, len(block.text))
        if end < len(block.text):
            boundary = block.text.rfind("\n", offset, end)
            if boundary >= offset:
                end = boundary + 1
        text = block.text[offset:end]
        if text.strip():
            yield Piece("CODE", (*path, block.language), text, line, line + text[:-1].count("\n"))
        line += text.count("\n")
        offset = end


def is_question_heading(heading: Heading) -> bool:
    return heading.question


def is_answer_heading(heading: Heading) -> bool:
    return heading.answer


def question_answer(body, i, heading, path):
    block = body[i]
    from_heading = i == 0 and heading is not None and is_question_heading(heading)
    if not from_heading and not QUESTION.match(block.text):
        return None
    parts = [heading.title] if from_heading else [block.text]
    start = heading.line if from_heading else block.line
    end = start if from_heading else block.end
    j = i if from_heading else i + 1
    answered = False
    # A heading already ends this section. Inside it a new question, table label,
    # or table also ends the candidate, even if no answer has been seen yet.
    while j < len(body) and type(body[j]) is Paragraph:
        part = body[j]
        if QUESTION.match(part.text):
            break
        if ANSWER.match(part.text):
            if answered:
                break
            answered = True
        parts.extend(["\n\n" if part.line > end + 1 else "\n", part.text])
        end = part.end
        j += 1
    if answered:
        return Piece("QA", path, "".join(parts), start, end), j
    return None


def section_pieces(heading: Heading | None, body, path, limit, allow_qa):
    i = 0
    context = []
    while i < len(body):
        block = body[i]
        if isinstance(block, Table):
            prefix = "\n".join((*path, *context))
            if block.rows:
                for line, row in enumerate(block.rows, block.line + 1 + block.has_separator):
                    fields = "; ".join(f"{k}: {v}" for k, v in zip(block.headers, row))
                    yield Piece("TABLE_ROW", path, f"{prefix}\n{fields}" if prefix else fields,
                                line, line)
            else:
                headers = "表头: " + "; ".join(block.headers)
                yield Piece("TABLE_HEADER", path, f"{prefix}\n{headers}" if prefix else headers,
                            block.line, block.line + block.has_separator)
            context.clear()
        elif isinstance(block, Code):
            yield from code_parts(block, path, limit)
            context.clear()
        elif allow_qa and (qa := question_answer(body, i, heading, path)):
            piece, i = qa
            yield piece
            context.clear()
            continue
        else:
            yield from prose(block, path, limit)
            if isinstance(block, TableLabel):
                context.append(block.text)
            else:
                context.clear()
        i += 1


def heading_qa(blocks, i):
    """Consume an explicit question heading and its answer heading plus content."""
    question = blocks[i]
    level = question.level
    parts = [question.title]
    end = question.line
    j = i + 1
    answer_level = None
    while j < len(blocks):
        block = blocks[j]
        if isinstance(block, Heading):
            if block.level <= level:
                break
            if answer_level is None:
                if not is_answer_heading(block):
                    break
                answer_level = block.level
                parts.extend(["\n", block.title])
                end = block.line
                j += 1
                continue
            if block.level <= answer_level:
                break
            parts.extend(["\n", block.title])
            end = block.line
            j += 1
        elif isinstance(block, (Table, TableLabel, Code)):
            break
        else:
            if answer_level is None and QUESTION.match(block.text):
                break
            parts.extend(["\n\n" if block.line > end + 1 else "\n", block.text])
            end = block.end
            j += 1
    if answer_level is None:
        return None
    return (parts, end), j


def chunk_blocks(
    document_id: str,
    blocks: list[Block],
    *,
    max_chars: int = MAX_CHARS,
    short_chars: int = SHORT_SECTION_CHARS,
    page_line: Callable[[int], tuple[int, int]] | None = None,
) -> list[Chunk]:
    if max_chars <= 0:
        raise ValueError("max_chars must be positive")
    stack: list[Heading] = []
    pieces: list[Piece] = []
    remaining = MAX_OUTPUT_CHARS

    def charge(units):
        nonlocal remaining
        remaining -= units
        if remaining < 0:
            raise ChunkLimitExceeded("Expanded chunks exceed the output budget")

    i = 0
    while i < len(blocks):
        heading = blocks[i]
        if isinstance(heading, Heading):
            while stack and stack[-1].level >= heading.level:
                stack.pop()
            qa = heading_qa(blocks, i) if page_line is None else None
            if qa:
                (parts, end), i = qa
                path = (*(h.title for h in stack), heading.title)
                charge(len("".join(parts)) + sum(map(len, path)) + 128)
                pieces.append(Piece("QA", path, "".join(parts), heading.line, end))
                continue
            stack.append(heading)
            i += 1
            continue
        # Collect paragraphs and tables until the next heading.
        body = []
        page = page_line(blocks[i].line)[0] if page_line else None
        while i < len(blocks) and not isinstance(blocks[i], Heading):
            if page_line and page_line(blocks[i].line)[0] != page:
                break
            body.append(blocks[i])
            i += 1
        path = tuple(h.title for h in stack)
        heading = stack[-1] if stack else None
        section = section_pieces(heading, body, path, max_chars, allow_qa=page_line is None)
        # Only prose directly under this heading can merge into the parent section.
        if (
            len(path) > 1
            and pieces
            and (not page_line or page_line(pieces[-1].end)[0] == page)
            and pieces[-1].start > stack[-2].line
            and pieces[-1].kind == "PARAGRAPH"
            and pieces[-1].path == path[:-1]
            and not any(isinstance(h, Interview) for h in stack)
            and all(type(b) is Paragraph for b in body)
            and sum(len(b.text) + 2 for b in body) <= short_chars
        ):
            section = list(section)
            combined = "\n\n".join([pieces[-1].text, heading.title, *(b.text for b in body)])
            if all(p.kind == "PARAGRAPH" for p in section) and len(combined) <= max_chars:
                charge(len(combined) - len(pieces[-1].text))
                pieces[-1].text = combined
                pieces[-1].end = body[-1].end
                continue
        interview = next((h for h in reversed(stack) if isinstance(h, Interview)), None)
        for piece in section:
            if interview and piece.kind == "PARAGRAPH":
                piece.kind = "QA"
                piece.text = interview.title + "\n" + piece.text
            charge(len(piece.text) + sum(map(len, piece.path)) + 128)
            pieces.append(piece)

    result = []
    # Identical normalized chunks under the same document/path/type are told apart by
    # their position among those identical siblings. Adding or removing an identical
    # earlier sibling renumbers the later ones, so their ids shift; content edits or
    # edits elsewhere in the section change only the affected chunk ids.
    occurrences: dict[tuple[str, tuple[str, ...], str, str], int] = {}
    for ordinal, piece in enumerate(pieces, 1):
        normalized = normalize_text(piece.text)
        occurrence_key = (document_id, piece.path, piece.kind, normalized)
        occurrence = occurrences.get(occurrence_key, 0)
        occurrences[occurrence_key] = occurrence + 1
        key = json.dumps(
            [document_id, list(piece.path), piece.kind, normalized, occurrence],
            separators=(",", ":"),
            ensure_ascii=False,
        )
        result.append(
            Chunk(
                hashlib.sha256(key.encode("utf-8")).hexdigest(),
                ordinal,
                piece.path,
                piece.kind,
                piece.text,
                source_anchor(piece, page_line),
            )
        )
    return result


def source_anchor(piece, page_line):
    if page_line is None:
        return f"L{piece.start}-L{piece.end}"
    page, start = page_line(piece.start)
    _, end = page_line(piece.end)
    return f"p{page}-L{start}" + (f"-L{end}" if end != start else "")


def normalize_text(text: str) -> str:
    """Whitespace-insensitive content identity; line moves keep the same chunk id."""
    return " ".join(text.split())
