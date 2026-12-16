package com.rerag.service.cache;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Process-local answer cache with a bounded number of entries and a per-entry time-to-live.
 * Least-recently-used entries are evicted first.
 *
 * <p>Development-only: it dies with the process and is not shared between instances. It exists so
 * the answer path and its tests can exercise cache semantics without Redis. Entries stored under
 * an old knowledge epoch are removed lazily and never served.
 */
public final class InMemoryAnswerCache implements AnswerCache {

    private final int maxEntries;
    private final KnowledgeEpoch knowledgeEpoch;
    private final Clock clock;
    private final Map<CacheKey, Entry> entries = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<CacheKey, Entry> eldest) {
            return size() > maxEntries;
        }
    };

    private record Entry(CachedAnswer answer, Instant expiresAt) {
    }

    public InMemoryAnswerCache(int maxEntries, KnowledgeEpoch knowledgeEpoch, Clock clock) {
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive");
        }
        this.maxEntries = maxEntries;
        this.knowledgeEpoch = Objects.requireNonNull(knowledgeEpoch, "knowledgeEpoch");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public synchronized Optional<CachedAnswer> get(CacheKey key) {
        Objects.requireNonNull(key, "key");
        pruneInvalid();
        Entry entry = entries.get(key);
        return entry == null ? Optional.empty() : Optional.of(entry.answer());
    }

    @Override
    public synchronized void put(CacheKey key, CachedAnswer answer, Duration ttl) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(answer, "answer");
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        pruneInvalid();
        entries.put(key, new Entry(answer, clock.instant().plus(ttl)));
    }

    @Override
    public synchronized void invalidateAll() {
        entries.clear();
    }

    @Override
    public synchronized int size() {
        pruneInvalid();
        return entries.size();
    }

    /** Drops entries from an older epoch and entries whose TTL has elapsed. */
    private void pruneInvalid() {
        long currentEpoch = knowledgeEpoch.current();
        Instant now = clock.instant();
        entries.entrySet().removeIf(entry -> entry.getKey().knowledgeEpoch() != currentEpoch
                || !now.isBefore(entry.getValue().expiresAt()));
    }
}
