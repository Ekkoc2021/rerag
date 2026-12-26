package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceQuery;
import java.util.Objects;

/** A planned sub-question and the exact retrieval criteria that should support it. */
public record SubQuestion(String id, String text, EvidenceQuery.Request criteria, String documentId) {
    public SubQuestion(String id, String text, EvidenceQuery.Request criteria) {
        this(id, text, criteria, null);
    }

    public SubQuestion {
        requireText(id, "id");
        requireText(text, "text");
        Objects.requireNonNull(criteria, "criteria");
    }

    private static void requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
