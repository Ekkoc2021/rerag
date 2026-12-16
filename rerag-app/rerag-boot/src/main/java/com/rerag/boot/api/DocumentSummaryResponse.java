package com.rerag.boot.api;

import java.time.Instant;

/** One document in a knowledge-space listing: its latest recorded version. */
public record DocumentSummaryResponse(String documentId, long version, int chunkCount,
                                      Instant updatedAt) {
}
