package com.rerag.service.reasoning;

import java.util.Objects;

/** One caller question plus the independently resolved authorization and applicability scope. */
public record ReasoningRequest(String question, RequestScope scope) {

    public ReasoningRequest {
        if (Objects.requireNonNull(question, "question").isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        Objects.requireNonNull(scope, "scope");
    }
}
