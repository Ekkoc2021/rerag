package com.rerag.service.ingest;

import java.time.Instant;
import java.util.Objects;

/**
 * One catalogued document version: the ingest metadata plus the number of chunks that version
 * published and the time the catalog entry was last written. The chunk ids themselves stay in
 * {@link DocumentVersionStore}; this entry only carries the count the inspection API needs.
 */
public record DocumentCatalogEntry(DocumentMetadata metadata, int chunkCount, Instant updatedAt) {

    public DocumentCatalogEntry {
        Objects.requireNonNull(metadata, "metadata");
        if (chunkCount <= 0) {
            throw new IllegalArgumentException("chunkCount must be positive");
        }
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
