package com.rerag.service.retrieval;

import java.util.List;

/** Offline ingestion port. Versions are positive and ordered per globally stable chunk ID. */
public interface ChunkIndexWriter {
    /**
     * Idempotently publishes one version of a chunk. Stale versions and identical retries are
     * ignored. A live record that differs in any field — text, visibility scope, dimensions,
     * validity window, or trust level — from the stored data at the same version is a
     * conflict and throws {@link IllegalArgumentException}, leaving the stored data unchanged.
     * Publishing a version that is already tombstoned is a replay and is silently ignored; only a
     * newer version may republish that chunk ID.
     *
     * @return {@link UpsertOutcome#CREATED} for a new chunk, {@link UpsertOutcome#REPLACED} when a
     *         newer version replaced stored data, or {@link UpsertOutcome#UNCHANGED} for an
     *         identical retry, stale event or tombstone replay
     */
    UpsertOutcome upsert(IndexedChunk chunk);

    /**
     * Atomically publishes one document version. Every chunk is validated against the current
     * index before any write: a same-version chunk that differs in content or metadata, a
     * duplicate id, a mixed-version batch, or a replay at or below a tombstoned version rejects
     * the whole batch without changing the index. Stale lower versions are ignored. Withdrawn
     * chunk ids may only be republished by a strictly higher version.
     */
    void publishVersion(List<IndexedChunk> chunks);

    /**
     * Withdraws through this version (even before publication). A version lower than the stored
     * highest version is ignored; a version equal to or newer than it takes effect. Only a newer
     * version may republish.
     */
    void withdraw(String chunkId, long documentVersion);

    /** Complete an entire document mutation before acknowledging it to readers.
     * Returns true for an index whose refresh can expose a new search snapshot. */
    default boolean refreshSearch() {
        return false;
    }
}
