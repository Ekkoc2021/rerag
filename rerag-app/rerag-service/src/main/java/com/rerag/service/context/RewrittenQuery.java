package com.rerag.service.context;

import java.util.Objects;

/**
 * Result of rewriting the current question with conversation context. Only the standalone
 * question text is produced; dimensions and authorization scope always stay server-owned.
 * {@code degraded} is true when rewriting failed and the original question was used.
 */
public record RewrittenQuery(String standaloneQuestion, String strategy, boolean degraded) {

    public RewrittenQuery {
        if (Objects.requireNonNull(standaloneQuestion, "standaloneQuestion").isBlank()) {
            throw new IllegalArgumentException("standaloneQuestion must not be blank");
        }
        standaloneQuestion = standaloneQuestion.strip();
        if (Objects.requireNonNull(strategy, "strategy").isBlank()) {
            throw new IllegalArgumentException("strategy must not be blank");
        }
    }
}
