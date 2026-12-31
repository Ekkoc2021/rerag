package com.rerag.boot.api;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.CacheKey;
import com.rerag.service.cache.CachedAnswer;
import java.time.Duration;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * A single-turn read, optionally owning the right to publish the cache fill.
 * Always close on a refusal, timeout, cancellation or graph failure too.
 */
record AnswerLookup(Optional<CachedAnswer> hit, BiConsumer<CachedAnswer, Duration> publish,
                    Runnable release) implements AutoCloseable {

    static AnswerLookup open(AnswerCache cache, Optional<CacheKey> key) {
        if (key.isEmpty()) return new AnswerLookup(Optional.empty(), (answer, ttl) -> {}, () -> {});
        if (cache instanceof SharedAnswerCache shared) return shared.lookup(key.get());
        return new AnswerLookup(cache.get(key.get()),
                (answer, ttl) -> cache.put(key.get(), answer, ttl), () -> {});
    }

    static AnswerLookup hit(CachedAnswer value) {
        return new AnswerLookup(Optional.of(value), (answer, ttl) -> {
            throw new IllegalStateException("A cache hit cannot overwrite its source");
        }, () -> {});
    }

    @Override public void close() { release.run(); }
}
