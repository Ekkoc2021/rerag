"""Local OCR. Never pass user filenames, flags or external URLs to the OCR process."""

import csv
import io
import os
import re
import subprocess
import threading
import time
from dataclasses import dataclass

from PIL import Image, ImageOps

MAX_PIXELS = 12_000_000
MAX_SCAN_PAGES = 12
MAX_SECONDS = 22
MIN_CONFIDENCE = 65
SLOTS = threading.BoundedSemaphore(1)


class OcrError(ValueError):
    """Unsafe or illegible input. Do not publish a partially parsed document."""


class OcrUnavailable(RuntimeError):
    """Retryable engine or capacity failure."""


@dataclass(frozen=True)
class Scan:
    lines: tuple[str, ...]
    confidence: int


def decode(tsv: str) -> Scan:
    groups: dict[tuple[str, ...], list[str]] = {}
    total = count = 0
    for word in csv.DictReader(io.StringIO(tsv), delimiter="\t", quoting=csv.QUOTE_NONE):
        text = (word.get("text") or "").strip()
        if not text or word.get("level") != "5":
            continue
        score = float(word["conf"])
        if not 0 <= score <= 100:
            raise OcrUnavailable("OCR returned invalid confidence")
        count += len(text)
        total += score * len(text)
        key = tuple(word[k] for k in ("block_num", "par_num", "line_num"))
        groups.setdefault(key, []).append(text)
    if count < 3 or total / count < MIN_CONFIDENCE:
        raise OcrError("OCR needs review: insufficient text or low confidence")
    lines = tuple(
        re.sub(r"(?<=[\u3400-\u9fff]) +(?=[\u3400-\u9fff])", "", " ".join(words))
        for words in groups.values()
    )
    return Scan(lines, round(total / count))


class Reader:
    def __init__(self):
        self.deadline = time.monotonic() + MAX_SECONDS
        self.pages = 0

    def read(self, image: Image.Image) -> Scan:
        if os.getenv("RERAG_OCR_ENABLED", "false").lower() != "true":
            raise OcrError("OCR is disabled")
        self.pages += 1
        if self.pages > MAX_SCAN_PAGES or image.width * image.height > MAX_PIXELS:
            raise OcrError("OCR page or pixel limit exceeded")
        if not SLOTS.acquire(blocking=False):
            raise OcrUnavailable("OCR busy")
        try:
            buf = io.BytesIO()
            ImageOps.autocontrast(ImageOps.exif_transpose(image).convert("L")).save(buf, "PNG")
            remaining = self.deadline - time.monotonic()
            if remaining <= 0:
                raise OcrUnavailable("OCR deadline reached")
            result = subprocess.run(
                ["tesseract", "stdin", "stdout", "-l", "chi_sim+eng", "--psm", "6", "tsv"],
                input=buf.getvalue(),
                stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL,
                env={**os.environ, "OMP_THREAD_LIMIT": "1"},
                check=True,
                timeout=min(remaining, 9),
            )
            return decode(result.stdout.decode("utf-8"))
        except (OSError, subprocess.SubprocessError, UnicodeError) as exc:
            raise OcrUnavailable("OCR engine unavailable or timed out") from exc
        finally:
            SLOTS.release()

    def pdf(self, page, number: int) -> Scan:
        if os.getenv("RERAG_OCR_ENABLED", "false").lower() != "true":
            raise OcrError(f"Page {number} appears scanned; OCR is disabled")
        if float(page.width) * float(page.height) * (200 / 72) ** 2 > MAX_PIXELS:
            raise OcrError("OCR page too large")
        # PDFium rendering is not thread-safe. Keep its work outside the parallel text path.
        if not RENDER.acquire(blocking=False):
            raise OcrUnavailable("OCR renderer busy")
        try:
            image = page.to_image(resolution=200).original
        except Exception as exc:
            raise OcrError(f"Page {number} OCR rendering failed") from exc
        finally:
            RENDER.release()
        try:
            return self.read(image)
        except OcrError as exc:
            raise OcrError(f"Page {number}: {exc}") from exc
        finally:
            image.close()


RENDER = threading.Lock()


def read_image(data: bytes, extension: str) -> Scan:
    try:
        with Image.open(io.BytesIO(data), formats=["JPEG", "PNG"]) as image:
            expected = "PNG" if extension == ".png" else "JPEG"
            if image.format != expected or getattr(image, "n_frames", 1) != 1:
                raise OcrError("Expected single image matching filename")
            return Reader().read(image)
    except (OSError, Image.DecompressionBombError) as exc:
        raise OcrError("Unreadable or oversized image") from exc
