package com.rerag.boot.api;

import java.time.Instant;
import java.util.Map;

/**
 * Full catalog metadata for one document version plus the number of published chunks. Generic
 * {@code dimensions} are exposed as a map.
 */
public record DocumentDetailResponse(String documentId, long version, String knowledgeSpace,
                                     String trustLevel, Map<String, String> dimensions,
                                     Instant validFrom, Instant validUntil, int chunkCount,
                                     Instant updatedAt) {
}
