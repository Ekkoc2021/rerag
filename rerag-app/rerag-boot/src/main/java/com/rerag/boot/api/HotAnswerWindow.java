package com.rerag.boot.api;

import com.rerag.service.cache.CachedAnswer;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.function.LongSupplier;

/** A bounded near cache. No JDBC or Redis work is performed inside the monitor. */
final class HotAnswerWindow {
    private record Entry(CachedAnswer answer, long expiresAt, boolean hot) {}

    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final int capacity;
    private final long ttlNanos;
    private final LongSupplier clock;

    HotAnswerWindow(int capacity, Duration ttl, LongSupplier clock) {
        if (capacity < 0 || capacity > 10_000 || ttl.isNegative() || ttl.compareTo(Duration.ofMinutes(5)) > 0)
            throw new IllegalArgumentException("Invalid near-cache capacity or TTL");
        this.capacity = capacity;
        this.ttlNanos = ttl.toNanos();
        this.clock = clock;
    }

    synchronized CachedAnswer get(String id) {
        Entry entry = entries.get(id);
        if (entry == null) return null;
        if (clock.getAsLong() - entry.expiresAt < 0) {
            if (!entry.hot) entries.put(id,new Entry(entry.answer,entry.expiresAt,true));
            return entry.answer;
        }
        entries.remove(id);
        return null;
    }

    // Start before the Redis round trip. A slow reply must not extend the original expiry.
    synchronized void put(String id, CachedAnswer answer, long started, long remainingMillis) {
        if (capacity == 0 || remainingMillis < 1) return;
        long lifetime = Math.min(ttlNanos, java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(remainingMillis));
        if (clock.getAsLong() - started >= lifetime) return;
        if (!entries.containsKey(id) && entries.size() >= capacity) {
            // Give recently reused keys a second chance, without scanning the entire cache.
            for (int i = 0; i < Math.min(capacity - 1, 8); i++) {
                var oldest = entries.firstEntry();
                var value = oldest.getValue();
                if (!value.hot || clock.getAsLong() >= value.expiresAt) break;
                entries.putLast(oldest.getKey(),new Entry(value.answer,value.expiresAt,false));
            }
            entries.pollFirstEntry();
        }
        entries.put(id, new Entry(answer, started + lifetime,false));
    }

    synchronized void clear() { entries.clear(); }
}
