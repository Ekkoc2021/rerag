package com.rerag.service.retrieval;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * Citable evidence plus the applicability metadata deterministic checks need. Dimensions are a
 * generic server-controlled map. A null validity bound means unbounded: the window is half-open,
 * including {@code validFrom} and excluding {@code validUntil}.
 */
public record EvidenceHit(String chunkId, long documentVersion, String sourceAnchor, String text,
                          Map<String, String> dimensions, Instant validFrom, Instant validUntil,
                          TrustLevel trust) {
    public EvidenceHit {
        RetrievalChecks.requireText(chunkId, "chunkId");
        RetrievalChecks.requirePositive(documentVersion, "documentVersion");
        RetrievalChecks.requireText(sourceAnchor, "sourceAnchor");
        RetrievalChecks.requireText(text, "text");
        dimensions = Dimensions.of(dimensions);
        Objects.requireNonNull(trust, "trust");
        if (validFrom != null && validUntil != null && !validFrom.isBefore(validUntil)) {
            throw new IllegalArgumentException("validUntil must be after validFrom");
        }
    }
}
