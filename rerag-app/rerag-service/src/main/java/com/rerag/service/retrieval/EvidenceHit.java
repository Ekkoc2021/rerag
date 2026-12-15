package com.rerag.service.retrieval;

import java.time.Instant;
import java.util.Objects;

/**
 * Citable evidence plus the applicability metadata deterministic checks need. A null validity
 * bound means unbounded: the window is half-open, including {@code validFrom} and excluding
 * {@code validUntil}.
 */
public record EvidenceHit(String chunkId, long documentVersion, String sourceAnchor, String text,
                          String productCode, String region, String channel,
                          Instant validFrom, Instant validUntil, TrustLevel trust) {
    public EvidenceHit {
        RetrievalChecks.requireText(chunkId, "chunkId");
        RetrievalChecks.requirePositive(documentVersion, "documentVersion");
        RetrievalChecks.requireText(sourceAnchor, "sourceAnchor");
        RetrievalChecks.requireText(text, "text");
        RetrievalChecks.requireText(productCode, "productCode");
        RetrievalChecks.requireText(region, "region");
        RetrievalChecks.requireText(channel, "channel");
        Objects.requireNonNull(trust, "trust");
        if (validFrom != null && validUntil != null && !validFrom.isBefore(validUntil)) {
            throw new IllegalArgumentException("validUntil must be after validFrom");
        }
    }
}
