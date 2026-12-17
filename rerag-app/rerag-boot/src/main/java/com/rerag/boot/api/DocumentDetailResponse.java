package com.rerag.boot.api;

import java.time.Instant;
import java.util.Map;

/**
 * Full catalog metadata for one document version plus the number of published chunks. The generic
 * {@code dimensions} map is authoritative; legacy productCode/region/channel are derived from it
 * when those keys exist for backward compatibility with existing clients.
 */
public record DocumentDetailResponse(String documentId, long version, String knowledgeSpace,
                                     String trustLevel, Map<String, String> dimensions,
                                     String productCode, String region, String channel,
                                     Instant validFrom, Instant validUntil, int chunkCount,
                                     Instant updatedAt) {
}
