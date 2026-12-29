import io
import subprocess

import pytest
from fpdf import FPDF
from PIL import Image

from app.ocr import OcrError, OcrUnavailable, Reader, Scan, decode, read_image
from app.pdf_parser import chunk_image, chunk_pdf


def bitmap(fmt="PNG"):
    buf = io.BytesIO()
    Image.new("RGB", (360, 460), "white").save(buf, fmt)
    return buf.getvalue()


def test_tsv_keeps_codes_and_joins_chinese():
    tsv = (
        "level\tblock_num\tpar_num\tline_num\tconf\ttext\n"
        "5\t1\t1\t1\t89\t设\n5\t1\t1\t1\t91\t备\n5\t1\t1\t2\t90\tZX702"
    )
    assert decode(tsv) == Scan(("设备", "ZX702"), 90)


@pytest.mark.parametrize(
    "text", ["", "level\tblock_num\tpar_num\tline_num\tconf\ttext\n5\t1\t1\t1\t22\t1234"]
)
def test_uncertain_text_requires_review(text):
    with pytest.raises(OcrError):
        decode(text)


def test_mixed_pages_no_footer_duplication(monkeypatch):
    monkeypatch.setenv("RERAG_OCR_ENABLED", "true")
    monkeypatch.setattr(Reader, "read", lambda self, image: Scan(("设备 ZX702", "45 天"), 91))
    doc = FPDF(unit="pt")
    doc.set_font("Helvetica", size=11)
    doc.add_page()
    doc.text(42, 60, "AB912")
    doc.add_page()
    doc.image(io.BytesIO(bitmap()), 30, 50, 530, 700)
    doc.text(270, 800, "Page 2")
    chunks = chunk_pdf("test", bytes(doc.output()))
    assert [(c.text, c.sourceAnchor) for c in chunks] == [
        ("AB912", "p1-L1"),
        ("设备 ZX702\n45 天", "p2-L1-L2@ocr-91"),
    ]


def test_jpeg_extension_and_anchor(monkeypatch):
    monkeypatch.setattr(Reader, "read", lambda self, image: Scan(("ZX702",), 94))
    assert chunk_image("d", bitmap("JPEG"), ".jpg")[0].sourceAnchor == "p1-L1@ocr-94"
    with pytest.raises(OcrError):
        read_image(bitmap(), ".jpg")


def test_timeout_releases_slot(monkeypatch):
    monkeypatch.setenv("RERAG_OCR_ENABLED", "true")

    def timed_out(*args, **kwargs):
        raise subprocess.TimeoutExpired("tesseract", 1)

    monkeypatch.setattr(subprocess, "run", timed_out)
    for _ in range(2):
        with pytest.raises(OcrUnavailable, match="timed out"):
            read_image(bitmap(), ".png")


def test_image_budget_before_ocr(monkeypatch):
    monkeypatch.setenv("RERAG_OCR_ENABLED", "true")
    monkeypatch.setattr("app.ocr.MAX_PIXELS", 1000)
    with pytest.raises(OcrError, match="limit"):
        read_image(bitmap(), ".png")
