package com.rerag.service.ingest;

import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.Objects;

/**
 * Immutable metadata for one version of an ingested document. A null product code means the
 * document is not tied to one product; a null validity bound means unbounded and the window is
 * half-open ({@code validFrom} inclusive, {@code validUntil} exclusive).
 */
public record DocumentMetadata(String documentId, long version, String knowledgeSpace,
                               TrustLevel trustLevel, String productCode, String region,
                               String channel, Instant validFrom, Instant validUntil) {

    public DocumentMetadata {
        requireText(documentId, "documentId");
        requirePositive(version, "version");
        requireText(knowledgeSpace, "knowledgeSpace");
        Objects.requireNonNull(trustLevel, "trustLevel");
        if (productCode != null) {
            requireText(productCode, "productCode");
        }
        requireText(region, "region");
        requireText(channel, "channel");
        if (validFrom != null && validUntil != null && !validFrom.isBefore(validUntil)) {
            throw new IllegalArgumentException("validUntil must be after validFrom");
        }
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
