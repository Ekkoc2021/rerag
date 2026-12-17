package com.rerag.service.retrieval;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Construct on the server from caller input and the independently resolved authorization scope. */
public record EvidenceQuery(Request request, Set<String> grantedSpaces) {
    public EvidenceQuery {
        Objects.requireNonNull(request, "request");
        grantedSpaces = Set.copyOf(grantedSpaces);
        grantedSpaces.forEach(space -> RetrievalChecks.requireText(space, "granted space"));
    }

    /**
     * Caller-supplied search criteria. Every query dimension must be present and equal on a hit;
     * an empty dimension map applies no dimension filter (only authorization, withdrawal and
     * validity filtering remain).
     */
    public record Request(String question, Map<String, String> dimensions, Instant asOf, int limit) {
        public Request {
            RetrievalChecks.requireText(question, "question");
            dimensions = Dimensions.of(dimensions);
            Objects.requireNonNull(asOf, "asOf");
            RetrievalChecks.requirePositive(limit, "limit");
        }

        /** Backward-compatible constructor mapping legacy fields to dimension keys. */
        public Request(String question, String productCode, String region, String channel,
                       Instant asOf, int limit) {
            this(question, legacyDimensions(productCode, region, channel), asOf, limit);
        }

        private static Map<String, String> legacyDimensions(String productCode, String region,
                                                            String channel) {
            Map<String, String> dims = new LinkedHashMap<>();
            if (productCode != null) {
                dims.put(Dimensions.PRODUCT, productCode);
            }
            if (region != null) {
                dims.put(Dimensions.REGION, region);
            }
            if (channel != null) {
                dims.put(Dimensions.CHANNEL, channel);
            }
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
    }
}
