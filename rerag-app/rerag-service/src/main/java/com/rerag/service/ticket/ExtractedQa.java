package com.rerag.service.ticket;

import java.util.Objects;

/**
 * Trusted QA experience extracted from one redacted ticket. All three text fields are non-blank
 * and confidence is a finite value in {@code [0, 1]}.
 */
public record ExtractedQa(String question, String cause, String solution, double confidence) {

    public ExtractedQa {
        question = requireText(question, "question");
        cause = requireText(cause, "cause");
        solution = requireText(solution, "solution");
        if (!Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0) {
            throw new IllegalArgumentException("confidence must be within [0, 1]");
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must not contain NUL");
        }
        return value;
    }
}
