package com.rerag.service.ingest;

import java.util.Objects;
import java.util.Set;

/**
 * Outcome of publishing one document version.
 *
 * <p>{@code chunkIds} is the immutable snapshot of the chunks this version owns. {@code changed}
 * is true when this call wrote or replaced index state (a new version, or a higher version that
 * supersedes earlier chunks); it is false for an idempotent replay of a version the version store
 * already recorded, where the index was left untouched. Callers use this to decide whether a
 * later catalog failure may roll the version back: rolling back an unchanged replay would destroy
 * evidence that was already live before the request.
 */
public record PublishResult(Set<String> chunkIds, boolean changed) {

    public PublishResult {
        Objects.requireNonNull(chunkIds, "chunkIds");
        if (chunkIds.isEmpty()) {
            throw new IllegalArgumentException("chunkIds must not be empty");
        }
        chunkIds = Set.copyOf(chunkIds);
    }
}
