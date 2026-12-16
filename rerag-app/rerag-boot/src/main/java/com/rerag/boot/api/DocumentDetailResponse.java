package com.rerag.boot.api;

import java.time.Instant;

/** Full catalog metadata for one document version plus the number of published chunks. */
public record DocumentDetailResponse(String documentId, long version, String knowledgeSpace,
                                     String trustLevel, String productCode, String region,
                                     String channel, Instant validFrom, Instant validUntil,
                                     int chunkCount, Instant updatedAt) {
}
