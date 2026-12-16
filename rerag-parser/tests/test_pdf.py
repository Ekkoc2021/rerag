import base64
from io import BytesIO
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from fpdf import FPDF
from PIL import Image

from app.main import app

URL = "/internal/v1/chunk-pdf"


def page():
    pdf = FPDF(unit="pt")
    pdf.add_page()
    pdf.set_font("Helvetica", size=11)
    return pdf


def post(client, data, **fields):
    return client.post(
        URL,
        json={
            "documentId": "doc",
            "filename": "manual.PDF",
            "contentBase64": base64.b64encode(data).decode(),
            **fields,
        },
    )


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setenv("RERAG_PARSER_TOKEN", "local-test")
    with TestClient(app, headers={"X-Internal-Token": "local-test"}) as http:
        yield http


def parsed(client, pdf):
    res = post(client, bytes(pdf.output()))
    assert res.status_code == 200, res.text
    assert res.json()["documentId"] == "doc"
    return res.json()["chunks"]


def test_pdf_layout_headings_prose_page_boundary_and_occurrences(client):
    pdf = page()
    pdf.set_font(size=18)
    pdf.text(30, 40, "Travel")
    pdf.set_font("Helvetica", style="B", size=12)
    pdf.text(30, 65, "Hotels")
    pdf.set_font("Helvetica", size=11)
    for y, text in [(90, "Q: Book?"), (104, "A: Yes.")]:
        pdf.text(30, y, text)
    pdf.add_page()
    pdf.text(30, 90, "Q: Book?")
    pdf.text(30, 104, "A: Yes.")
    chunks = parsed(client, pdf)
    assert [c["text"] for c in chunks] == ["Q: Book?\nA: Yes."] * 2
    assert [c["sourceAnchor"] for c in chunks] == ["p1-L3-L4", "p2-L1-L2"]
    assert all(
        c["headingPath"] == ["Travel", "Hotels"] and c["chunkType"] == "PARAGRAPH" for c in chunks
    )
    assert [c["ordinal"] for c in chunks] == [1, 2]
    assert chunks[0]["chunkId"] != chunks[1]["chunkId"] and parsed(client, pdf) == chunks


def test_ruled_table_rows_do_not_leak_into_prose(client):
    pdf = page()
    pdf.text(30, 40, "Table: Hotel rates")
    pdf.text(30, 54, "Conditions: foreign travel")
    for i, row in enumerate([("City", "Limit"), ("Berlin", "90"), ("Paris", "100")]):
        for j, cell in enumerate(row):
            x, y = 30 + 100 * j, 70 + 20 * i
            pdf.rect(x, y, 100, 20)
            pdf.text(x + 3, y + 14, cell)
    chunks = parsed(client, pdf)
    rows = [c for c in chunks if c["chunkType"] == "TABLE_ROW"]
    assert [c["sourceAnchor"] for c in rows] == ["p1-L4", "p1-L5"]
    assert [c["text"] for c in rows] == [
        f"Table: Hotel rates\nConditions: foreign travel\nCity: {city}; Limit: {limit}"
        for city, limit in [("Berlin", 90), ("Paris", 100)]
    ]
    assert not any("Berlin" in c["text"] or "Limit" in c["text"] for c in chunks if c not in rows)


def test_pdf_short_child_can_merge_only_on_same_page(client):
    pdf = page()
    pdf.set_font(size=18)
    pdf.text(30, 40, "Travel")
    pdf.set_font(size=11)
    pdf.text(30, 60, "Rules")
    pdf.set_font(size=14)
    pdf.text(30, 85, "Hotels")
    pdf.set_font(size=11)
    pdf.text(30, 105, "Book early")
    pdf.add_page()
    pdf.set_font(size=14)
    pdf.text(30, 40, "Flights")
    pdf.set_font(size=11)
    pdf.text(30, 60, "Reserve now")
    first, second = parsed(client, pdf)
    assert first["text"] == "Rules\n\nHotels\n\nBook early" and first["sourceAnchor"] == "p1-L2-L4"
    assert second["headingPath"] == ["Travel", "Flights"] and second["sourceAnchor"] == "p2-L2"


@pytest.mark.skipif(
    not Path("C:/Windows/Fonts/simsun.ttc").is_file(), reason="SimSun TTC not installed"
)
def test_embedded_chinese_text(client):
    pdf = page()
    pdf.add_font("simsun", fname="C:/Windows/Fonts/simsun.ttc")
    pdf.set_font("simsun", size=11)
    pdf.text(30, 40, "请携带证件")
    assert parsed(client, pdf)[0]["text"] == "请携带证件"


@pytest.mark.parametrize(
    ("fields", "status"),
    [
        ({"filename": "a.txt"}, 415),
        ({"contentBase64": "!!!"}, 400),
        ({"contentBase64": ""}, 400),
        ({"documentId": " "}, 400),
        ({}, 400),
    ],
)
def test_invalid_pdf(client, fields, status):
    assert post(client, b"not PDF", **fields).status_code == status


def test_pdf_over_decoded_limit(client):
    assert post(client, b"x" * (2 * 1024 * 1024 + 1)).status_code == 413


@pytest.mark.parametrize(
    ("env", "token", "status"), [(None, None, 503), ("k", None, 401), ("k", "x", 401)]
)
def test_pdf_auth_precedes_decoding(monkeypatch, env, token, status):
    monkeypatch.delenv("RERAG_PARSER_TOKEN", raising=False)
    if env:
        monkeypatch.setenv("RERAG_PARSER_TOKEN", env)
    with TestClient(app, headers={"X-Internal-Token": token} if token else {}) as http:
        assert post(http, b"invalid").status_code == status


def test_image_only_pdf_is_not_success(client):
    pdf = page()
    img = BytesIO()
    Image.new("RGB", (10, 10), "white").save(img, format="PNG")
    pdf.image(img, 30, 30, 30, 30)
    response = post(client, bytes(pdf.output()))
    assert response.status_code == 400 and "OCR" in response.json()["detail"]


def place_image(pdf, x, y, w, h):
    img = BytesIO()
    Image.new("RGB", (20, 20), "gray").save(img, format="PNG")
    pdf.image(img, x, y, w, h)


def test_large_scan_with_selectable_footer_rejects_whole_document(client):
    pdf = page()
    pdf.text(40, 60, "Text page")
    pdf.add_page()
    place_image(pdf, 30, 50, 530, 700)
    pdf.text(270, 800, "Page 2")
    res = post(client, bytes(pdf.output()))
    assert res.status_code == 400
    detail = res.json()["detail"]
    assert "Page 2" in detail
    assert "74%" in detail
    assert "5 selectable characters" in detail
    assert "OCR" in detail


@pytest.mark.parametrize(
    "box",
    ["[0 0 0 0]", "[0 0 595.28 0]"],
)
def test_zero_area_mediabox_is_rejected_not_500(client, box):
    pdf = page()
    pdf.text(30, 40, "Text")
    data = bytes(pdf.output())
    marker = b"[0 0 595.28 841.89]"
    patched = data.replace(marker, box.encode().ljust(len(marker)))
    assert patched != data
    response = post(client, patched)
    assert response.status_code == 400
    assert "Page 1" in response.json()["detail"]


def test_duplicate_overlapping_images_do_not_inflate_scan_coverage(client):
    pdf = page()
    for _ in range(8):
        place_image(pdf, 100, 100, 200, 200)
    pdf.text(30, 60, "Short policy.")
    (chunk,) = parsed(client, pdf)
    assert chunk["text"] == "Short policy."


def test_oversized_image_coverage_clips_to_page_bounds(client):
    pdf = page()
    place_image(pdf, -50, -50, 700, 900)
    pdf.text(30, 60, "Footer only")
    res = post(client, bytes(pdf.output()))
    assert res.status_code == 400
    detail = res.json()["detail"]
    assert "Page 1" in detail
    assert "100%" in detail
    assert "10 selectable characters" in detail


def test_logo_does_not_hide_selectable_body(client):
    pdf = page()
    place_image(pdf, 30, 30, 40, 30)
    pdf.text(30, 100, "Short policy.")
    (chunk,) = parsed(client, pdf)
    assert (chunk["text"], chunk["sourceAnchor"]) == ("Short policy.", "p1-L1")


def test_outside_note_in_stair_step_table_is_prose_exactly_once(client):
    pdf = page()
    for x, y, text in [(30, 40, "Name"), (130, 40, "Price"), (30, 60, "Basic")]:
        pdf.rect(x, y, 100, 20)
        pdf.text(x + 3, y + 14, text)
    pdf.text(135, 74, "Outside note")  # no lower-right cell
    chunks = parsed(client, pdf)
    rows = [c for c in chunks if c["chunkType"] == "TABLE_ROW"]
    assert len(rows) == 1 and "Name: Basic" in rows[0]["text"]
    assert [c["text"] for c in chunks if c["chunkType"] == "PARAGRAPH"] == ["Outside note"]
    assert sum(c["text"].count("Outside note") for c in chunks) == 1


def test_heading_only_pdf_keeps_anchored_text_on_each_page(client):
    pdf = page()
    pdf.set_font(size=20)
    pdf.text(30, 60, "Regulations")
    pdf.add_page()
    pdf.set_font(size=16)
    pdf.text(30, 60, "Retail")
    chunks = parsed(client, pdf)
    assert [(c["text"], c["sourceAnchor"]) for c in chunks] == [
        ("Regulations", "p1-L1"),
        ("Retail", "p2-L1"),
    ]


def test_pdf_page_limit(client):
    pdf = page()
    for _ in range(100):
        pdf.add_page()
    assert post(client, bytes(pdf.output())).status_code == 413


def test_pdf_expansion_uses_existing_budget(client, monkeypatch):
    monkeypatch.setattr("app.chunker.MAX_OUTPUT_CHARS", 130)
    pdf = page()
    pdf.text(30, 40, "Budget")
    assert post(client, bytes(pdf.output())).status_code == 413
