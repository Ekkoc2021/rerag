"""Line-oriented Markdown subset; all source positions are one-based and inclusive."""

import re
from dataclasses import dataclass
from pathlib import PurePath

QUESTION = re.compile(r"^\s*(?:Q|问|问题)\s*[:：]", re.IGNORECASE)
ANSWER = re.compile(r"^\s*(?:A|答|答案)\s*[:：]", re.IGNORECASE)


@dataclass(frozen=True)
class Heading:
    line: int
    level: int
    title: str

    @property
    def question(self) -> bool:
        return self.title == "问题" or bool(QUESTION.match(self.title))

    @property
    def answer(self) -> bool:
        return self.title == "答案" or bool(ANSWER.match(self.title))


@dataclass(frozen=True)
class Paragraph:
    line: int
    text: str

    @property
    def end(self) -> int:
        return self.line + self.text.count("\n")


@dataclass(frozen=True)
class TableLabel(Paragraph):
    """Markdown caption or applicability line, also retained as source prose."""


@dataclass(frozen=True)
class Code(Paragraph):
    language: str


@dataclass(frozen=True)
class Interview(Heading):
    """Keep the original question as a parent for all following answer fragments."""


@dataclass(frozen=True)
class Table:
    line: int
    headers: tuple[str, ...]
    rows: list[tuple[str, ...]]
    # Markdown has a separator line; a PDF grid starts its data on the next logical line.
    has_separator: bool = True


Block = Heading | Paragraph | Table
HEADING = re.compile(r"^ {0,3}(#{1,6})[ \t]+(.+?)\s*$")
FENCE = re.compile(r"^ {0,3}(`{3,}|~{3,})")
MARKDOWN_EXTENSIONS = {".md", ".markdown"}
TABLE_CONTEXT = re.compile(
    r"^(?:表名|表题|适用条件|适用范围|table|conditions?|applies to)\s*[:：]", re.IGNORECASE
)


def table_label(line: str) -> bool:
    line = line.strip()
    return bool(TABLE_CONTEXT.match(line)) or (
        line.endswith("表") and not QUESTION.match(line) and not ANSWER.match(line)
    )


def mark_table_labels(blocks: list[Block]) -> None:
    """Only a run of caption/condition lines directly preceding a real table is metadata."""
    labels = []
    while blocks and type(blocks[-1]) is Paragraph:
        paragraph = blocks[-1]
        lines = paragraph.text.split("\n")
        cut = len(lines)
        while cut and table_label(lines[cut - 1]):
            cut -= 1
            labels.append(TableLabel(paragraph.line + cut, lines[cut]))
        if cut == len(lines):
            break
        blocks.pop()
        if cut:
            blocks.append(Paragraph(paragraph.line, "\n".join(lines[:cut])))
            break
    blocks.extend(reversed(labels))


def cells(line: str) -> tuple[str, ...]:
    line = line.strip().removeprefix("|")
    if line.endswith("|") and not line.endswith("\\|"):
        line = line[:-1]
    return tuple(c.strip().replace("\\|", "|") for c in re.split(r"(?<!\\)\|", line))


def table_at(lines: list[str], i: int) -> Table | None:
    if i + 1 >= len(lines) or "|" not in lines[i] or "|" not in lines[i + 1]:
        return None
    separator = cells(lines[i + 1])
    if not all(re.fullmatch(r":?-{3,}:?", c) for c in separator):
        return None
    headers = cells(lines[i])
    if len(headers) != len(separator) or not all(headers):
        return None
    rows = []
    j = i + 2
    while j < len(lines) and "|" in lines[j] and not HEADING.match(lines[j]):
        row = cells(lines[j])
        if len(row) != len(headers):
            break  # Preserve malformed rows as prose instead of dropping unlabelled values.
        rows.append(row)
        j += 1
    return Table(i + 1, headers, rows)


def parse(filename: str, content: str, *, course: bool = False) -> list[Block]:
    ext = PurePath(filename).suffix.lower()
    if ext not in MARKDOWN_EXTENSIONS | {".txt"}:
        raise ValueError("Supported extensions: .md, .markdown, .txt")
    markdown = ext in MARKDOWN_EXTENSIONS
    lines = content.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    blocks: list[Block] = []
    start = i = 0
    if course and markdown and lines[0].lstrip("\ufeff") == "---":
        for n in range(1, min(len(lines), 32)):
            if lines[n] == "---":
                if any(s.startswith(("saved:", "source:")) for s in lines[1:n]):
                    start = i = n + 1
                break

    def flush():
        if i > start:
            blocks.append(Paragraph(start + 1, "\n".join(lines[start:i])))

    while i < len(lines):
        line = lines[i]
        if markdown and (fence := FENCE.match(line)):
            flush()
            marker = fence[1]
            i += 1
            first = i
            end = len(lines)
            while i < len(lines):
                closer = lines[i].strip()
                i += 1
                if closer.startswith(marker) and not closer.strip(marker[0]):
                    end = i - 1
                    break
            if course:
                text = "\n".join(lines[first:end])
                if text.strip():
                    blocks.append(Code(first + 1, text, line[fence.end():].strip()[:48] or "text"))
        elif markdown and (heading := HEADING.match(line)):
            flush()
            title = re.sub(r"\s+#+$", "", heading[2])
            interview = course and re.match(r"^(?:A\d+-\d+|[BC]\d+)[：:.、]", title)
            blocks.append((Interview if interview else Heading)(i + 1, len(heading[1]), title))
            i += 1
        elif markdown and (table := table_at(lines, i)):
            flush()
            mark_table_labels(blocks)
            blocks.append(table)
            i += 2 + len(table.rows)
        elif not line.strip():
            flush()
            i += 1
        else:
            # Mark boundaries even when adjacent FAQ entries have no blank separator.
            if QUESTION.match(line) or ANSWER.match(line):
                flush()
                start = i
            i += 1
            continue
        start = i
    flush()
    return blocks
