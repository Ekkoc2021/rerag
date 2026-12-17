package com.rerag.service.retrieval;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * Citable evidence plus the applicability metadata deterministic checks need. Dimensions are a
 * generic server-controlled map; the legacy product/region/channel accessors read the
 * {@code product}, {@code region} and {@code channel} keys when present. A null validity bound
 * means unbounded: the window is half-open, including {@code validFrom} and excluding
 * {@code validUntil}.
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

    /** Backward-compatible constructor for legacy product/region/channel evidence. */
    public EvidenceHit(String chunkId, long documentVersion, String sourceAnchor, String text,
                       String productCode, String region, String channel, Instant validFrom,
                       Instant validUntil, TrustLevel trust) {
        this(chunkId, documentVersion, sourceAnchor, text,
                Dimensions.legacy(Objects.requireNonNull(productCode, "productCode"),
                        Objects.requireNonNull(region, "region"),
                        Objects.requireNonNull(channel, "channel")),
                validFrom, validUntil, trust);
    }

    public String productCode() {
        return dimensions.get(Dimensions.PRODUCT);
    }

    public String region() {
        return dimensions.get(Dimensions.REGION);
    }

    public String channel() {
        return dimensions.get(Dimensions.CHANNEL);
    }
}
