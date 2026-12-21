package com.rerag.service.context;

import java.util.Objects;

/** Request to re-recall historical messages relevant to the current question. */
public record RecallRequest(String conversationId, String userId, String query, int topK,
                            int maxTokens) {

    public RecallRequest {
        if (Objects.requireNonNull(conversationId, "conversationId").isBlank()) {
            throw new IllegalArgumentException("conversationId must not be blank");
        }
        if (Objects.requireNonNull(userId, "userId").isBlank()) {
            throw new IllegalArgumentException("userId must not be blank");
        }
        Objects.requireNonNull(query, "query");
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be positive");
        }
        if (maxTokens < 0) {
            throw new IllegalArgumentException("maxTokens must not be negative");
        }
    }
}
