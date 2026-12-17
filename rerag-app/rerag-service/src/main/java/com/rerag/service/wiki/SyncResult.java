package com.rerag.service.wiki;

import java.util.List;
import java.util.Objects;

/**
 * Outcome of one Wiki sync batch. Counters cover every page returned by the source exactly once:
 * {@code synced} created or replaced evidence, {@code skipped} was an unchanged replay or a no-op
 * delete marker, {@code deleted} withdrew a previously published document and {@code failed}
 * collected a per-page error without aborting the rest of the batch.
 */
public record SyncResult(int synced, int skipped, int deleted, int failed,
                         List<PageError> errors) {

    public SyncResult {
        requireNonNegative(synced, "synced");
        requireNonNegative(skipped, "skipped");
        requireNonNegative(deleted, "deleted");
        requireNonNegative(failed, "failed");
        errors = List.copyOf(Objects.requireNonNull(errors, "errors"));
    }

    /** Convenience constructor for a summary without per-page errors. */
    public SyncResult(int synced, int skipped, int deleted, int failed) {
        this(synced, skipped, deleted, failed, List.of());
    }

    private static void requireNonNegative(int value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }

    /**
     * One per-page failure. {@code errorCode} is optional and, when produced by the sync service,
     * holds the {@code ReragException} code (for example
     * {@code RERAG_INGEST_VERSION_CONFLICT} or {@code RERAG_INGEST_VERSION_STALE}) or the exception's
     * simple class name for non-typed failures. The message is safe to log and never contains the
     * wiki token.
     */
    public record PageError(String pageId, String errorCode, String message) {

        public PageError {
            Objects.requireNonNull(pageId, "pageId");
            Objects.requireNonNull(message, "message");
        }

        /** Convenience constructor for callers that only have a page id and message. */
        public PageError(String pageId, String message) {
            this(pageId, null, message);
        }
    }
}
