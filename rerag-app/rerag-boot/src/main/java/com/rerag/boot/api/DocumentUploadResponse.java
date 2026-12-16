package com.rerag.boot.api;

/** Successful upload envelope: the document version and how many chunks it published. */
public record DocumentUploadResponse(String documentId, long version, int chunkCount) {
}
