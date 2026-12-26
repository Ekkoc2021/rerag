from app.chunker import chunk_blocks
from app.parser import parse


def test_course_code_and_anchors():
    md = "---\nsaved: yesterday\n---\n# Chapter\n~~~yaml\nx: 1\ny: 2\n" + "a" * 12 + "\n~~~"
    chunks = chunk_blocks("d", parse("c.md", md, course=True), max_chars=6)
    assert [c.text.strip() for c in chunks] == ["x: 1", "y: 2", "aaaaaa", "aaaaaa"]
    assert all(c.chunkType == "CODE" and c.headingPath == ("Chapter", "yaml") for c in chunks)
    assert [c.sourceAnchor for c in chunks] == ["L6-L6", "L7-L7", "L8-L8", "L8-L8"]
    assert not any(c.chunkType == "CODE" for c in chunk_blocks("d", parse("c.md", md)))


def test_questions_do_not_leak():
    md = "### A1-2：题\n参考答案\n\n追问\n### C1. 题\n下一问\n## 其他\n结尾"
    chunks = chunk_blocks("d", parse("c.md", md, course=True))
    assert [c.chunkType for c in chunks] == ["QA", "QA", "QA", "PARAGRAPH"]
    assert "A1-2" in chunks[1].text and "A1-2" not in chunks[2].text
    assert chunks[2].sourceAnchor == "L6-L6"
