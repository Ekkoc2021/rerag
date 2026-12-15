from app.chunker import chunk_blocks
from app.parser import Heading, parse


def test_header_only_table_without_name_keeps_headers():
    chunks = chunk_blocks("doc", parse("表.md", "|名称|价格|\n|---|---|"))
    assert [(c.chunkType, c.text, c.sourceAnchor) for c in chunks] == [
        ("TABLE_HEADER", "表头: 名称; 价格", "L1-L2")
    ]


def test_header_only_table_with_name_keeps_headers_and_context():
    text = "表名：家庭套餐\n适用条件：仅限后付费\n|名称|价格|\n|---|---|"
    result = chunk_blocks("doc", parse("表.md", text))
    (header,) = [c for c in result if c.chunkType == "TABLE_HEADER"]
    assert header.text == "表名：家庭套餐\n适用条件：仅限后付费\n表头: 名称; 价格"
    assert header.sourceAnchor == "L3-L4"
    assert any("表名：家庭套餐" in c.text for c in result if c.chunkType == "PARAGRAPH")


def test_q_colon_question_and_a_colon_answer_headings_pair():
    text = "## Q: How?\n说明\n### A: Do it\n步骤"
    blocks = parse("faq.md", text)
    result = chunk_blocks("doc", blocks)
    (qa,) = result
    assert qa.chunkType == "QA" and qa.headingPath == ("Q: How?",)
    assert "How?" in qa.text and "Do it" in qa.text and "步骤" in qa.text
    assert (qa.sourceAnchor, qa.text) == ("L1-L4", "Q: How?\n说明\nA: Do it\n步骤")


def test_answer_heading_with_or_without_colon_and_sibling_keeps_parent_level():
    for answer_heading in ("### 答案：", "### 答案"):
        text = f"# FAQ\n## 问题：How?\n补充\n{answer_heading}\nDo it.\n### 其他\n信息"
        result = chunk_blocks("doc", parse("faq.md", text))
        assert [c.chunkType for c in result] == ["QA", "PARAGRAPH"]
        assert result[0].sourceAnchor == "L2-L5"
        assert "补充" in result[0].text and "Do it." in result[0].text
        assert (result[1].headingPath, result[1].text) == (("FAQ", "其他"), "信息")


def test_qa_does_not_cross_new_question_table_or_unrelated_heading():
    barriers = [
        "### Q: Another?",
        "|项目|\n|---|\n|住宿|",
        "### 其他\n信息\n\n### A: Later",
    ]
    for barrier in barriers:
        text = f"## Q: 原问题？\n补充\n{barrier}"
        result = chunk_blocks("doc", parse("faq.md", text))
        assert not any(c.chunkType == "QA" and "原问题" in c.text for c in result)
        assert any("补充" in c.text for c in result)


def test_markdown_parser_exposes_heading_levels_for_qa_headings():
    blocks = parse("faq.md", "## Q: How?\n### A: Do it")
    assert [(b.level, b.title) for b in blocks if isinstance(b, Heading)] == [
        (2, "Q: How?"),
        (3, "A: Do it"),
    ]
