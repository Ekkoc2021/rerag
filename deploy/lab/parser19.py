"""Run inside each parser image with the same /fixtures directory, no network."""

import base64
import hashlib
import json
import time
from pathlib import Path

from fastapi import HTTPException

from app.main import PDFRequest, pdf

for file in sorted(Path("/fixtures").glob("*")):
    binary = file.read_bytes()
    body = PDFRequest(
        documentId="fixture",
        filename=file.name,
        contentBase64=base64.b64encode(binary).decode(),
    )
    row = {"name": file.name, "digest": hashlib.sha256(binary).hexdigest()}
    start = time.monotonic()
    try:
        chunks = pdf(body).chunks
        row.update(
            status=200,
            chunks=[{"anchor": c.sourceAnchor, "text": c.text} for c in chunks],
        )
    except HTTPException as error:
        row.update(status=error.status_code, detail=error.detail)
    row["ms"] = round((time.monotonic() - start) * 1000, 2)
    print(json.dumps(row, ensure_ascii=False), flush=True)
