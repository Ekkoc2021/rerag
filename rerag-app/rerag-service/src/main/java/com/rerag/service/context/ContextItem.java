package com.rerag.service.context;

import java.time.Instant;
import java.util.Objects;

/**
 * One normalized piece of conversation context. All providers map their data to this shape so
 * the assembler can deduplicate, budget-trim and render uniformly. Context items are only used to
 * understand follow-up questions; they are never answer evidence.
 */
public record ContextItem(
        String id,
        ContextSource source,
        Long seq,
        String role,
        String text,
        int tokenEstimate,
        int priority,
        String provider,
        Instant createdAt) {

    public ContextItem {
        id = requireText(id, "id");
        Objects.requireNonNull(source, "source");
        if (seq != null && seq < 0) {
            throw new IllegalArgumentException("seq must not be negative");
        }
        role = requireText(role, "role");
        Objects.requireNonNull(text, "text");
        if (text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("text must not contain NUL");
        }
        if (tokenEstimate < 0) {
            throw new IllegalArgumentException("tokenEstimate must not be negative");
        }
        provider = requireText(provider, "provider");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    private static String requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must not contain NUL");
        }
        return value;
    }
}
