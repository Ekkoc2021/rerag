package com.rerag.service.retrieval;

import java.time.Instant;
import java.util.Objects;

/** Evidence plus its access and applicability metadata. A null end means no expiration. */
public record IndexedChunk(EvidenceHit hit, String space, String productCode, String region,
                           String channel, Instant validFrom, Instant validUntil) {
    public IndexedChunk {
        Objects.requireNonNull(hit, "hit");
        RetrievalChecks.requireText(space, "space");
        RetrievalChecks.requireText(productCode, "productCode");
        RetrievalChecks.requireText(region, "region");
        RetrievalChecks.requireText(channel, "channel");
        Objects.requireNonNull(validFrom, "validFrom");
        if (validUntil != null && !validFrom.isBefore(validUntil)) {
            throw new IllegalArgumentException("validUntil must be after validFrom");
        }
    }
}
