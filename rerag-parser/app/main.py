import os
from secrets import compare_digest

from fastapi import Depends, FastAPI, Header, HTTPException
from pydantic import BaseModel

from .chunker import Chunk, ChunkLimitExceeded, chunk_blocks
from .parser import parse

app = FastAPI(title="rerag-parser")


@app.get("/health")
async def health() -> dict[str, str]:
    return {"status": "ok"}


MAX_CONTENT_BYTES = 2 * 1024 * 1024


class ChunkRequest(BaseModel):
    documentId: str
    filename: str
    content: str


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
        blocks = parse(request.filename, request.content)
    except ValueError as exc:
        raise HTTPException(415, str(exc)) from exc
    try:
        chunks = chunk_blocks(request.documentId, blocks)
    except ChunkLimitExceeded as exc:
        raise HTTPException(413, str(exc)) from exc
    return ChunkResponse(documentId=request.documentId, chunks=chunks)
