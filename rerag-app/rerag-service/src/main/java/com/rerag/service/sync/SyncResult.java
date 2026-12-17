package com.rerag.service.sync;

/** Outcome of synchronizing one business source as a document version snapshot. */
public record SyncResult(String documentId, long version, int rowCount, boolean changed) {

    public SyncResult {
        if (documentId == null || documentId.isBlank() || documentId.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("documentId must not be blank or contain NUL");
        }
        if (version <= 0) {
            throw new IllegalArgumentException("version must be positive");
        }
        if (rowCount < 0) {
            throw new IllegalArgumentException("rowCount must not be negative");
        }
    }
}
