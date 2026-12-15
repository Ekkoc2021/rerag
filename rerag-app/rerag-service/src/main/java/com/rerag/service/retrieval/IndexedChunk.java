package com.rerag.service.retrieval;

import java.util.Objects;

/**
 * A citable chunk plus the access space it belongs to. Applicability metadata lives on the hit so
 * every backend returns the same evidence shape it was given.
 */
public record IndexedChunk(EvidenceHit hit, String space) {
    public IndexedChunk {
        Objects.requireNonNull(hit, "hit");
        RetrievalChecks.requireText(space, "space");
    }
}
