import pytest
from fastapi.testclient import TestClient

from app import chunker
from app.chunker import chunk_blocks
from app.main import app
from app.parser import Heading, Paragraph, Table, parse


def test_blocks_expose_source_heading_level_and_table_columns():
    assert parse("doc.md", "## 价目\r\n说明\r\n|名称|价格|\r\n|---|---:|\r\n|A\\|B|10|") == [
        Heading(1, 2, "价目"),
        Paragraph(2, "说明"),
        Table(3, ("名称", "价格"), [("A|B", "10")]),
    ]


def test_question_answer_headings_keep_all_answer_paragraphs(monkeypatch):
    monkeypatch.setenv("RERAG_PARSER_TOKEN", "test")
    with TestClient(app, headers={"X-Internal-Token": "test"}) as client:
        response = client.post(
            "/internal/v1/chunk",
            json={
                "documentId": "faq",
                "filename": "faq.md",
                "content": "# FAQ\n## 问题\n如何办理？\n### 答案\n携带证件。\n\n到营业厅办理。\n## 其他\n信息",
            },
        )
    assert response.status_code == 200
    qa, other = response.json()["chunks"]
    assert qa["chunkType"] == "QA" and qa["headingPath"] == ["FAQ", "问题"]
    assert qa["sourceAnchor"] == "L2-L7"
    assert "如何办理？" in qa["text"] and "到营业厅办理。" in qa["text"]
    assert other["text"] == "信息"


def test_qa_answer_ending_in_table_word_is_not_a_caption_without_a_table():
    text = "Q:如何办理？\nA:填写申请表\n\n请携带申请表\n请到营业厅。"
    (qa,) = chunk_blocks("doc", parse("指南.md", text))
    assert (qa.chunkType, qa.text) == ("QA", text)


def test_short_section_is_not_merged_across_duplicate_parent_headings():
    text = "# A\nold\n# A\n## Child\nnew"
    chunks = chunk_blocks("doc", parse("a.md", text))
    assert [c.headingPath for c in chunks] == [("A",), ("A", "Child")]


def test_table_with_caption_and_condition_paragraph_instead_of_heading():
    text = "营业厅资费表\n适用条件：仅限新用户\n|名称|价格|\n|---|---|\n|A|10|"
    row = chunk_blocks("doc", parse("a.md", text))[-1]
    assert row.text.startswith("营业厅资费表\n适用条件：仅限新用户\n")


def test_chunk_size_can_be_configured():
    chunks = chunk_blocks("doc", parse("a.txt", "甲乙丙丁戊己"), max_chars=4)
    assert [c.text for c in chunks] == ["甲乙丙丁", "戊己"]


def test_table_context_expansion_is_bounded(monkeypatch):
    monkeypatch.setenv("RERAG_PARSER_TOKEN", "test")
    with TestClient(app, headers={"X-Internal-Token": "test"}) as client:
        response = client.post(
            "/internal/v1/chunk",
            json={
                "documentId": "doc",
                "filename": "a.md",
                "content": "# " + "价" * 4096 + "\n|A|\n|---|\n" + "|1|\n" * 2500,
            },
        )
    assert response.status_code == 413


def test_table_metadata_after_ordinary_prose_stays_with_its_own_table():
    text = (
        "请先核对账户。\n表名：家庭套餐\n适用条件：仅限后付费\n"
        "|套餐|\n|---|\n|基础|\n|进阶|\n\n|设备|\n|---|\n|网关|"
    )
    result = chunk_blocks("doc", parse("资费.md", text))
    assert any("请先核对账户。" in c.text for c in result if c.chunkType == "PARAGRAPH")
    rows = [c for c in result if c.chunkType == "TABLE_ROW"]
    assert [c.sourceAnchor for c in rows] == ["L6-L6", "L7-L7", "L11-L11"]
    assert [c.text for c in rows] == [
        "表名：家庭套餐\n适用条件：仅限后付费\n套餐: " + name for name in ("基础", "进阶")
    ] + ["设备: 网关"]


def test_hotel_qa_does_not_swallow_following_table_context():
    text = (
        "Q:酒店要预订吗？\nA:要。\n\n表名：住宿限额\n适用条件：仅限境外出差\n"
        "|地区|限额|\n|---|---|\n|甲地|100|"
    )
    result = chunk_blocks("doc", parse("差旅.md", text))
    (qa,) = [c for c in result if c.chunkType == "QA"]
    assert (qa.text, qa.sourceAnchor) == ("Q:酒店要预订吗？\nA:要。", "L1-L2")
    (row,) = [c for c in result if c.chunkType == "TABLE_ROW"]
    assert row.sourceAnchor == "L8-L8"
    assert row.text == "表名：住宿限额\n适用条件：仅限境外出差\n地区: 甲地; 限额: 100"


@pytest.mark.parametrize(
    ("filename", "question", "answer"),
    [
        ("问答.txt", "Q:酒店要预订吗？", "A:要。"),
        ("问答.md", "## 问题：酒店要预订吗？", "### 答案\n要。"),
    ],
)
def test_multi_paragraph_question_is_paired(filename, question, answer):
    text = question + "\n\n境外出差。\n\n需要提前几天？\n\n" + answer
    (qa,) = chunk_blocks("doc", parse(filename, text))
    assert qa.chunkType == "QA" and qa.sourceAnchor == f"L1-L{len(text.splitlines())}"
    for detail in ("酒店要预订吗？", "境外出差。", "需要提前几天？", "要。"):
        assert detail in qa.text


@pytest.mark.parametrize("barrier", ["Q:另一个问题？", "## 无关章节", "|项目|\n|---|\n|住宿|"])
def test_unanswered_question_does_not_claim_later_answer_across_boundary(barrier):
    text = "Q:原问题？\n\n原问题补充。\n\n" + barrier + "\n\nA:后来回复。"
    result = chunk_blocks("doc", parse("差旅.md", text))
    assert not any("原问题" in c.text for c in result if c.chunkType == "QA")
    assert all(
        any(term in c.text for c in result) for term in ("原问题？", "原问题补充。", "后来回复。")
    )


def test_merged_child_is_charged_exactly_once_at_budget_boundary(monkeypatch):
    text = "# 指南\n父段\n## 地区\n子段🙂"
    blocks = parse("doc.md", text)
    expected = "父段\n\n地区\n\n子段🙂"
    exact = 128 + len("指南") + len(expected)
    monkeypatch.setattr(chunker, "MAX_OUTPUT_CHARS", exact)
    (result,) = chunk_blocks("doc", blocks)
    assert result.text == expected
    monkeypatch.setattr(chunker, "MAX_OUTPUT_CHARS", exact - 1)
    with pytest.raises(chunker.ChunkLimitExceeded):
        chunk_blocks("doc", blocks)
