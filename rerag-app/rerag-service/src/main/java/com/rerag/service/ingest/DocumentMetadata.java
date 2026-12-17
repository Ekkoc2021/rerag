package com.rerag.service.ingest;

import com.rerag.service.retrieval.Dimensions;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable metadata for one version of an ingested document. Dimensions are a generic map whose
 * allowed and required keys are defined by the target knowledge space's schema. A null validity
 * bound means unbounded and the window is half-open ({@code validFrom} inclusive,
 * {@code validUntil} exclusive).
 */
public record DocumentMetadata(String documentId, long version, String knowledgeSpace,
                               TrustLevel trustLevel, Map<String, String> dimensions,
                               Instant validFrom, Instant validUntil) {

    public DocumentMetadata {
        requireText(documentId, "documentId");
        requirePositive(version, "version");
        requireText(knowledgeSpace, "knowledgeSpace");
        Objects.requireNonNull(trustLevel, "trustLevel");
        dimensions = Dimensions.of(dimensions);
        if (validFrom != null && validUntil != null && !validFrom.isBefore(validUntil)) {
            throw new IllegalArgumentException("validUntil must be after validFrom");
        }
    }

    /** Backward-compatible constructor mapping legacy fields to dimension keys. */
    public DocumentMetadata(String documentId, long version, String knowledgeSpace,
                            TrustLevel trustLevel, String productCode, String region,
                            String channel, Instant validFrom, Instant validUntil) {
        this(documentId, version, knowledgeSpace, trustLevel,
                legacyDimensions(productCode, region, channel), validFrom, validUntil);
    }

    private static Map<String, String> legacyDimensions(String productCode, String region,
                                                        String channel) {
        if (region == null) {
            throw new NullPointerException("region");
        }
        if (channel == null) {
            throw new NullPointerException("channel");
        }
        Map<String, String> dims = new LinkedHashMap<>();
        if (productCode != null) {
            dims.put(Dimensions.PRODUCT, productCode);
        }
        dims.put(Dimensions.REGION, region);
        dims.put(Dimensions.CHANNEL, channel);
        return dims;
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
