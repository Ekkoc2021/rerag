package com.rerag.service.observ;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class InMemoryTraceStoreTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    @Test
    void savesAndFindsATraceById() {
        InMemoryTraceStore store = new InMemoryTraceStore(10);
        AnswerTrace trace = trace("trace-1");

        store.save(trace);

        assertThat(store.find("trace-1")).contains(trace);
        assertThat(store.size()).isEqualTo(1);
    }

    @Test
    void anUnknownTraceIdIsEmpty() {
        InMemoryTraceStore store = new InMemoryTraceStore(10);

        assertThat(store.find("missing")).isEmpty();
    }

    @Test
    void evictsTheOldestEntryWhenTheBoundIsExceeded() {
        InMemoryTraceStore store = new InMemoryTraceStore(2);

        store.save(trace("trace-1"));
        store.save(trace("trace-2"));
        store.save(trace("trace-3"));

        assertThat(store.find("trace-1")).isEmpty();
        assertThat(store.find("trace-2")).isPresent();
        assertThat(store.find("trace-3")).isPresent();
        assertThat(store.size()).isEqualTo(2);
    }

    @Test
    void rejectsANonPositiveCapacity() {
        assertThatThrownBy(() -> new InMemoryTraceStore(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxEntries");
    }

    private static AnswerTrace trace(String traceId) {
        return new AnswerTrace(traceId, "alice", List.of("retail"), "A 套餐价格？", "A", "GE",
                "shop", NOW, "ANSWER_READY", null, false, 1, false, 1, 12L, NOW);
    }
}
