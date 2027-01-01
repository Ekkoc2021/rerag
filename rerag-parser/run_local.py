"""Run just the parser for a desktop Java instance, from a terminal or an IDE."""

import os
import shutil
from pathlib import Path

import uvicorn

from app.main import app

TOKEN_FILE = Path(__file__).resolve().parents[1] / ".m2/local/secrets/lab.parser.token"


def main() -> None:
    try:
        token = TOKEN_FILE.read_text(encoding="utf-8").strip()
    except OSError as error:
        raise SystemExit(f"Cannot read {TOKEN_FILE}. Check the local lab setup.") from error
    if not token:
        raise SystemExit(f"Empty parser token in {TOKEN_FILE}")
    os.environ["RERAG_PARSER_TOKEN"] = token
    if shutil.which("tesseract"):
        os.environ.setdefault("RERAG_OCR_ENABLED", "true")
    else:
        os.environ["RERAG_OCR_ENABLED"] = "false"
        print("Tesseract not found. OCR is off. Markdown, text and text PDFs still work.")
    uvicorn.run(app, host="127.0.0.1", port=18081)


if __name__ == "__main__":
    main()
