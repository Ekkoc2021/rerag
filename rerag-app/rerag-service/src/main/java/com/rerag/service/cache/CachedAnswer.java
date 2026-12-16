package com.rerag.service.cache;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * A verified public answer, stored exactly as the answer API returned it. Citation numbers have
 * already been rewritten to the public order and citation text is already truncated the same way
 * generation and verification saw it, so serving a cached value cannot change the wire contract.
 *
 * <p>Only {@code ANSWER_READY}, non-degraded results with an answer and at least one citation are
 * ever stored; refusals and escalations are never cacheable.
 */
public record CachedAnswer(String answer, List<Citation> citations, Instant createdAt) {

    public CachedAnswer {
        if (Objects.requireNonNull(answer, "answer").isBlank()) {
            throw new IllegalArgumentException("answer must not be blank");
        }
        citations = List.copyOf(Objects.requireNonNull(citations, "citations"));
        if (citations.isEmpty()) {
            throw new IllegalArgumentException("a cached answer requires cited evidence");
        }
        Objects.requireNonNull(createdAt, "createdAt");
    }

    /** Minimal citable evidence copied from the public response. */
    public record Citation(String chunkId, long documentVersion, String sourceAnchor, String text) {

        public Citation {
            Objects.requireNonNull(chunkId, "chunkId");
            requirePositive(documentVersion);
            Objects.requireNonNull(sourceAnchor, "sourceAnchor");
            Objects.requireNonNull(text, "text");
        }

        private static void requirePositive(long documentVersion) {
            if (documentVersion <= 0) {
                throw new IllegalArgumentException("documentVersion must be positive");
            }
        }
    }
}
