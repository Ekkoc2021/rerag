package com.rerag.service.observ;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Process-local trace store with a bounded number of entries. The oldest inserted trace is evicted
 * first, so a burst of traffic cannot grow memory without limit.
 *
 * <p>Development-only: entries die with the process and are not shared between instances. The
 * production path should persist {@link AnswerTrace} in PostgreSQL (one row per answer, indexed by
 * trace id and user id) behind the same {@link TraceStore} port; the owner check stays in the API
 * layer so both adapters share it.
 */
public final class InMemoryTraceStore implements TraceStore {

    public static final int DEFAULT_MAX_ENTRIES = 10_000;

    private final int maxEntries;
    private final Map<String, AnswerTrace> traces;

    public InMemoryTraceStore() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public InMemoryTraceStore(int maxEntries) {
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive");
        }
        this.maxEntries = maxEntries;
        this.traces = new LinkedHashMap<>(16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, AnswerTrace> eldest) {
                return size() > maxEntries;
            }
        };
    }

    @Override
    public synchronized void save(AnswerTrace trace) {
        Objects.requireNonNull(trace, "trace");
        traces.put(trace.traceId(), trace);
    }

    @Override
    public synchronized Optional<AnswerTrace> find(String traceId) {
        Objects.requireNonNull(traceId, "traceId");
        return Optional.ofNullable(traces.get(traceId));
    }

    /** Number of retained traces, at most the configured bound. */
    public synchronized int size() {
        return traces.size();
    }
}
