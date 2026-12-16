package com.rerag.service.cache;

import java.time.Duration;
import java.util.Optional;

/**
 * Process-level cache for verified answers. Implementations must treat an entry whose knowledge
 * epoch no longer matches {@link KnowledgeEpoch#current()} as a miss, and must never return an
 * entry past its time-to-live.
 *
 * <p>This port is intentionally small; the current adapter is in-memory and development-only. A
 * Redis adapter can implement the same contract later without changing the answer path. That
 * adapter must share both the knowledge epoch and the pipeline version across instances; otherwise
 * an invalidation or a pipeline change on one instance would not be visible to the others.
 */
public interface AnswerCache {

    /** Returns a live entry for the key, or empty when absent, expired or from an older epoch. */
    Optional<CachedAnswer> get(CacheKey key);

    /** Stores an entry for at most {@code ttl}. */
    void put(CacheKey key, CachedAnswer answer, Duration ttl);

    /** Removes every entry regardless of epoch or TTL. */
    void invalidateAll();

    /** Number of entries that are currently serveable (live epoch and unexpired). */
    int size();
}
