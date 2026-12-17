package com.rerag.service.ticket;

import java.util.List;
import java.util.Objects;

/**
 * Outcome of one ticket import batch. {@code extracted} counts tickets whose extractor returned a
 * non-skipped QA (before the confidence threshold); {@code skippedLowConfidence} counts those below
 * the threshold; {@code skippedDuplicate} counts candidates dropped by normalized-question dedupe;
 * {@code published} is the size of the published snapshot; {@code changed} is the ingest result.
 * Per-ticket failures are collected in {@code errors} with a machine-readable error code.
 */
public record ImportResult(int ticketsRead, int extracted, int skippedLowConfidence,
                           int skippedDuplicate, int published, boolean changed,
                           List<TicketError> errors) {

    public ImportResult {
        requireNonNegative(ticketsRead, "ticketsRead");
        requireNonNegative(extracted, "extracted");
        requireNonNegative(skippedLowConfidence, "skippedLowConfidence");
        requireNonNegative(skippedDuplicate, "skippedDuplicate");
        requireNonNegative(published, "published");
        errors = List.copyOf(Objects.requireNonNull(errors, "errors"));
    }

    private static void requireNonNegative(int value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }

    /** One per-ticket failure with a safe message (PII masked). */
    public record TicketError(String ticketId, String errorCode, String message) {

        public TicketError {
            ticketId = com.rerag.service.observ.PiiRedactor.redact(
                    ticketId == null ? "" : ticketId);
            errorCode = Objects.requireNonNull(errorCode, "errorCode");
            message = com.rerag.service.observ.PiiRedactor.redact(
                    Objects.requireNonNull(message, "message"));
        }
    }
}
