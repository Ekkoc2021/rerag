import base64
import binascii
import os
from pathlib import PurePath
from secrets import compare_digest

from fastapi import Depends, FastAPI, Header, HTTPException
from pydantic import BaseModel

from .chunker import Chunk, ChunkLimitExceeded, chunk_blocks
from .ocr import OcrError, OcrUnavailable
from .parser import parse
from .pdf_parser import InvalidPDF, chunk_image, chunk_pdf

app = FastAPI(title="rerag-parser")


@app.get("/health")
async def health() -> dict[str, str]:
    return {"status": "ok"}


MAX_CONTENT_BYTES = 2 * 1024 * 1024


class ChunkRequest(BaseModel):
    documentId: str
    filename: str
    content: str
    course: bool = False


class ChunkResponse(BaseModel):
    documentId: str
    chunks: list[Chunk]


def require_token(x_internal_token: str | None = Header(None)) -> None:
    expected = os.getenv("RERAG_PARSER_TOKEN", "")
    if not expected.strip():
        raise HTTPException(503, "Internal token not configured")
    if not x_internal_token or not compare_digest(x_internal_token.encode(), expected.encode()):
        raise HTTPException(401, "Invalid internal token")


@app.post("/internal/v1/chunk", dependencies=[Depends(require_token)])
def chunk(request: ChunkRequest) -> ChunkResponse:
    """Requires X-Internal-Token matching RERAG_PARSER_TOKEN, including on loopback.

    Unconfigured service: 503. Missing/incorrect token: 401. The decoded content
    limit is 2 MiB in UTF-8. Ordinals and inclusive source lines both start at 1.
    """
    if len(request.content.encode("utf-8")) > MAX_CONTENT_BYTES:
        raise HTTPException(413, "Document exceeds the UTF-8 content limit")
    if not all(value.strip() for value in (request.documentId, request.filename, request.content)):
        raise HTTPException(400, "documentId, filename and content must not be blank")
    try:
        blocks = parse(request.filename, request.content, course=request.course)
    except ValueError as exc:
        raise HTTPException(415, str(exc)) from exc
    try:
        chunks = chunk_blocks(request.documentId, blocks)
    except ChunkLimitExceeded as exc:
        raise HTTPException(413, str(exc)) from exc
    return ChunkResponse(documentId=request.documentId, chunks=chunks)


class PDFRequest(BaseModel):
    documentId: str
    filename: str
    contentBase64: str


@app.post('/internal/v1/chunk-pdf', dependencies=[Depends(require_token)])
def pdf(request: PDFRequest) -> ChunkResponse:
    """Parse text PDFs and ruled tables (2 MiB decoded, 100 pages). Same token as /chunk.

    Scan pages and PNG/JPEG files use local OCR when enabled. Page-local anchors use
    logical lines; a table row counts as one line. Embedded Chinese text does not need
    a system font at runtime; SimSun is used only to generate a Chinese test fixture.
    """
    if not all(v.strip() for v in (request.documentId, request.filename, request.contentBase64)):
        raise HTTPException(400, 'documentId, filename and contentBase64 must not be blank')
    extension = PurePath(request.filename).suffix.lower()
    if extension not in {".pdf", ".jpg", ".jpeg", ".png"}:
        raise HTTPException(415, "Expected PDF, PNG or JPEG")
    if len(request.contentBase64) > 4 * ((MAX_CONTENT_BYTES + 2) // 3):
        raise HTTPException(413, 'PDF exceeds the decoded content limit')
    try:
        data = base64.b64decode(request.contentBase64, validate=True)
    except (ValueError, binascii.Error) as exc:
        raise HTTPException(400, 'Invalid PDF base64') from exc
    if len(data) > MAX_CONTENT_BYTES:
        raise HTTPException(413, 'PDF exceeds the decoded content limit')
    try:
        if extension == ".pdf":
            chunks = chunk_pdf(request.documentId, data)
        else:
            chunks = chunk_image(request.documentId, data, extension)
    except ChunkLimitExceeded as exc:
        raise HTTPException(413, str(exc)) from exc
    except OcrUnavailable as exc:
        raise HTTPException(503, str(exc)) from exc
    except (InvalidPDF, OcrError) as exc:
        raise HTTPException(400, str(exc)) from exc
    return ChunkResponse(documentId=request.documentId, chunks=chunks)
