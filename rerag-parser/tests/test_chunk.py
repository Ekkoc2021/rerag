import pytest
from fastapi.testclient import TestClient

from app.main import app


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setenv("RERAG_PARSER_TOKEN", "test-secret")
    with TestClient(app, headers={"X-Internal-Token": "test-secret"}) as http:
        yield http


def post(client, content="正文", filename="manual.md", document_id="doc-1"):
    return client.post(
        "/internal/v1/chunk",
        json={
            "documentId": document_id,
            "filename": filename,
            "content": content,
        },
    )


def chunks(client, content, **kwargs):
    response = post(client, content, **kwargs)
    assert response.status_code == 200, response.text
    return response.json()["chunks"]


def test_wire_contract(client):
    response = post(client, "# 手册\r\n说明", "manual.MARKDOWN")
    assert response.status_code == 200
    data = response.json()
    assert set(data) == {"documentId", "chunks"}
    assert data["documentId"] == "doc-1"
    (chunk,) = data["chunks"]
    assert isinstance(chunk["chunkId"], str) and chunk["chunkId"]
    assert chunk == {
        "chunkId": chunk["chunkId"],
        "ordinal": 1,
        "headingPath": ["手册"],
        "chunkType": "PARAGRAPH",
        "text": "说明",
        "sourceAnchor": "L2-L2",
    }


def test_heading_levels_and_siblings(client):
    text = "# 手册\n### 办理\n" + "甲" * 100 + "\n## 取消\n" + "乙" * 100
    assert [c["headingPath"] for c in chunks(client, text)] == [["手册", "办理"], ["手册", "取消"]]


def test_short_child_merges_into_parent_without_losing_child_label(client):
    (chunk,) = chunks(client, "# 手册\n办理前请确认。\n## 地区\n仅限本地。")
    assert chunk["headingPath"] == ["手册"]
    assert chunk["sourceAnchor"] == "L2-L4"
    assert all(term in chunk["text"] for term in ["办理前请确认。", "地区", "仅限本地。"])


def test_long_paragraph_preserves_every_code_point_and_source_order(client):
    text = (" 条款🙂" * 333) + "\n结束。"
    result = chunks(client, text, filename="manual.txt")
    assert len(result) > 1
    assert all(0 < len(c["text"]) <= 500 for c in result)
    assert "".join(c["text"] for c in result) == text
    assert [c["ordinal"] for c in result] == list(range(1, len(result) + 1))
    assert result[0]["sourceAnchor"] == "L1-L1"
    assert result[-1]["sourceAnchor"].endswith("L2")


def test_table_rows_carry_title_scope_and_named_values(client):
    text = (
        "# 资费\n## 月费表\n适用条件：仅限营业厅\n\n套餐 | 月费\n:---|---:\n"
        "基础 | 30 GEL\n升级 | 45 GEL"
    )
    rows = [c for c in chunks(client, text) if c["chunkType"] == "TABLE_ROW"]
    assert len(rows) == 2
    for row, name, price, anchor in zip(rows, ["基础", "升级"], ["30", "45"], ["L7-L7", "L8-L8"]):
        assert row["headingPath"] == ["资费", "月费表"]
        assert row["sourceAnchor"] == anchor
        assert row["text"].index("月费表") < row["text"].index(name)
        assert row["text"].index("仅限营业厅") < row["text"].index(price)
        assert "套餐" in row["text"] and "月费" in row["text"] and price + " GEL" in row["text"]


def test_qa_pairs_remain_separate_even_when_answer_is_long(client):
    answer = "请查看规则。" * 120
    first = f"Q: 办理条件？\n\nA: {answer}"
    second = "Q: 费用？\nA: 30 GEL"
    pairs = chunks(client, first + "\n" + second, filename="faq.txt")
    assert [(c["chunkType"], c["text"]) for c in pairs] == [("QA", first), ("QA", second)]


def test_chinese_question_heading_and_answer(client):
    (chunk,) = chunks(client, "# FAQ\n## 问题：如何开通？\n答案：请携带证件。")
    assert chunk["chunkType"] == "QA"
    assert "如何开通？" in chunk["text"] and "请携带证件。" in chunk["text"]
    assert chunk["sourceAnchor"] == "L2-L3"


def test_plain_text_preserves_paragraphs_without_interpreting_markdown(client):
    result = chunks(client, "# literal\r\nfirst\r\n\r\n| not a table |", filename="note.TXT")
    assert [(c["text"], c["headingPath"], c["sourceAnchor"]) for c in result] == [
        ("# literal\nfirst", [], "L1-L2"),
        ("| not a table |", [], "L4-L4"),
    ]


def test_fenced_code_is_not_indexed(client):
    (chunk,) = chunks(client, "# 正文\n```markdown\n# 假标题\nQ: 假问题\n```\n规则")
    assert (chunk["headingPath"], chunk["text"]) == (["正文"], "规则")


def test_chunk_ids_identify_document_path_and_position_not_version_or_text(client):
    def ids(text, doc="文档"):
        return [c["chunkId"] for c in chunks(client, text, document_id=doc)]

    text = "# 手册\n说明\n\n说明"
    original = ids(text)
    assert len(set(original)) == 2
    assert original == ids(text.replace("\n", "\r\n")) == ids(text.replace("说明", "正文"))
    assert set(original).isdisjoint(ids(text, "另一个文档"))
    assert set(original).isdisjoint(ids(text.replace("手册", "规则")))


@pytest.mark.parametrize("filename", ["price.pdf", "doc.docx", "a.md.exe", "no_extension"])
def test_unsupported_extension(client, filename):
    assert post(client, filename=filename).status_code == 415


@pytest.mark.parametrize("field", ["documentId", "filename", "content"])
def test_blank_input(client, field):
    data = {"documentId": "doc", "filename": "doc.md", "content": "text"}
    data[field] = " \t\n"
    assert client.post("/internal/v1/chunk", json=data).status_code == 400


def test_content_size_is_measured_in_utf8_bytes(client):
    assert post(client, "价" * (2 * 1024 * 1024 // 3 + 1)).status_code == 413


@pytest.mark.parametrize("token", [None, "incorrect"])
def test_token_required(monkeypatch, token):
    monkeypatch.setenv("RERAG_PARSER_TOKEN", "test-secret")
    with TestClient(app, headers={"X-Internal-Token": token} if token else {}) as http:
        assert post(http).status_code == 401


def test_unconfigured_token_fails_closed_even_locally(client, monkeypatch):
    monkeypatch.delenv("RERAG_PARSER_TOKEN")
    assert post(client).status_code == 503
