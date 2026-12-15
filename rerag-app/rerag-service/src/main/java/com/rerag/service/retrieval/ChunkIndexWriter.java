package com.rerag.service.retrieval;

/** Offline ingestion port. Versions are positive and ordered per globally stable chunk ID. */
public interface ChunkIndexWriter {
    /**
     * Idempotently publishes one version of a chunk. Stale versions and identical retries are
     * ignored. A live record that differs in any field — text, visibility scope, product, region,
     * channel, validity window, or trust level — from the stored data at the same version is a
     * conflict and throws {@link IllegalArgumentException}, leaving the stored data unchanged.
     * Publishing a version that is already tombstoned is a replay and is silently ignored; only a
     * newer version may republish that chunk ID.
     */
    void upsert(IndexedChunk chunk);

    /**
     * Withdraws through this version (even before publication). A version lower than the stored
     * highest version is ignored; a version equal to or newer than it takes effect. Only a newer
     * version may republish.
     */
    void withdraw(String chunkId, long documentVersion);
}
