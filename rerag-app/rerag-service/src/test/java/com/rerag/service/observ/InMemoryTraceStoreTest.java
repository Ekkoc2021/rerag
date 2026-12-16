package com.rerag.service.observ;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class InMemoryTraceStoreTest extends TraceStoreContract {

    private static final int MAX_ENTRIES = 2;

    private final InMemoryTraceStore store = new InMemoryTraceStore(MAX_ENTRIES);

    @Override
    protected TraceStore store() {
        return store;
    }

    @Override
    protected int maxEntries() {
        return MAX_ENTRIES;
    }

    @Test
    void rejectsANonPositiveCapacity() {
        assertThatThrownBy(() -> new InMemoryTraceStore(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxEntries");
    }

    @Test
    void exposesTheRetainedEntryCount() {
        store.save(trace("trace-1", NOW));
        store.save(trace("trace-2", NOW.plusSeconds(1)));
        store.save(trace("trace-3", NOW.plusSeconds(2)));

        assertThat(store.size()).isEqualTo(MAX_ENTRIES);
    }
}
