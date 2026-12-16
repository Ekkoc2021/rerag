package com.rerag.service.observ;

import java.util.Optional;

/**
 * Read/write port for per-answer traces. The online answer path saves one trace per successful
 * answer run (including refusals and escalations); the trace endpoint reads it back by id.
 *
 * <p>Trace capture is diagnostic, so callers must fail open: an unavailable store must not turn a
 * valid answer into an error. The current adapter is a bounded in-memory reference implementation;
 * a production adapter can persist the same immutable record to PostgreSQL later, and must enforce
 * the owner check itself when the read path is moved closer to the store.
 */
public interface TraceStore {

    /** Stores or replaces one trace. */
    void save(AnswerTrace trace);

    /** Returns the trace for this id, or empty when absent (or already evicted). */
    Optional<AnswerTrace> find(String traceId);
}
