package com.rerag.service.cache;

/** Process-local epoch counter. Every instance starts at zero. */
public final class InMemoryKnowledgeEpoch implements KnowledgeEpoch {

    private long epoch;

    @Override
    public synchronized long current() {
        return epoch;
    }

    @Override
    public synchronized long bump() {
        return ++epoch;
    }
}
