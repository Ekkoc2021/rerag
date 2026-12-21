package com.rerag.service.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.observ.AnswerTrace;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.observ.TraceStoreContract;
import com.rerag.service.persistence.mapper.AnswerTraceMapper;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@SpringJUnitConfig(JdbcPersistenceTestConfig.class)
@TestPropertySource(properties = {
        "rerag.persistence.mode=jdbc",
        "rerag.persistence.trace-max-rows=2"
})
class JdbcTraceStoreTest extends TraceStoreContract {

    private static final int MAX_ENTRIES = 2;

    @Autowired
    private TraceStore traceStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AnswerTraceMapper traceMapper;

    @Override
    protected TraceStore store() {
        return traceStore;
    }

    @Override
    protected int maxEntries() {
        return MAX_ENTRIES;
    }

    @BeforeEach
    void cleanTable() {
        jdbcTemplate.update("DELETE FROM answer_trace");
    }

    @Test
    void retentionDeletesRowsBeyondTheConfiguredBound() {
        for (int i = 1; i <= 4; i++) {
            traceStore.save(trace("trace-" + i, NOW.plusSeconds(i)));
        }

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM answer_trace", Long.class))
                .isEqualTo((long) MAX_ENTRIES);
        assertThat(traceStore.find("trace-1")).isEmpty();
        assertThat(traceStore.find("trace-2")).isEmpty();
        assertThat(traceStore.find("trace-3")).isPresent();
        assertThat(traceStore.find("trace-4")).isPresent();
    }

    @Test
    void rejectsANonPositiveRetentionBound() {
        assertThatThrownBy(() -> new JdbcTraceStore(traceMapper, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxRows");
    }

    @Test
    void defaultConstructorUsesTheDocumentedRetentionBound() {
        JdbcTraceStore store = new JdbcTraceStore(traceMapper);
        AnswerTrace trace = new AnswerTrace("trace-default", "alice", List.of("retail"),
                "问题？", dims(), NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW);

        store.save(trace);

        assertThat(store.find("trace-default")).contains(trace);
        assertThat(JdbcTraceStore.DEFAULT_MAX_ROWS).isEqualTo(10_000);
    }

    @Test
    void concurrentFirstSaveOfTheSameTraceSucceeds() throws Exception {
        for (int i = 0; i < 8; i++) {
            AnswerTrace trace = trace("first-trace-" + i, NOW.plusSeconds(i));
            ConcurrencyTestSupport.runConcurrently(2, () -> traceStore.save(trace));

            assertThat(traceStore.find(trace.traceId())).contains(trace);
        }
    }

    @Test
    void acceptsLongTextValuesAndRejectsNulCharacters() {
        String longValue = "x".repeat(5000);
        String longDimension = "d".repeat(256);
        AnswerTrace longTrace = new AnswerTrace("t".repeat(5000), longValue,
                List.of(longValue), "问题",
                Map.of("product", longDimension, "region", longDimension,
                        "channel", longDimension),
                NOW, longValue, longValue, true, 2, true, 3, 99L, NOW);
        traceStore.save(longTrace);
        assertThat(traceStore.find(longTrace.traceId())).contains(longTrace);

        List<java.util.function.Supplier<AnswerTrace>> badTraces = List.of(
                () -> new AnswerTrace("trace\0id", "alice", List.of("retail"), "问题", dims(),
                        NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW),
                () -> new AnswerTrace("trace-user", "alice\0", List.of("retail"), "问题", dims(),
                        NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW),
                () -> new AnswerTrace("trace-space", "alice", List.of("retail\0"), "问题",
                        dims(), NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW),
                () -> new AnswerTrace("trace-question", "alice", List.of("retail"), "问题\0",
                        dims(), NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW),
                () -> new AnswerTrace("trace-product", "alice", List.of("retail"), "问题",
                        Map.of("product", "A\0", "region", "GE", "channel", "shop"),
                        NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW),
                () -> new AnswerTrace("trace-region", "alice", List.of("retail"), "问题",
                        Map.of("product", "A", "region", "GE\0", "channel", "shop"),
                        NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW),
                () -> new AnswerTrace("trace-channel", "alice", List.of("retail"), "问题",
                        Map.of("product", "A", "region", "GE", "channel", "shop\0"),
                        NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW),
                () -> new AnswerTrace("trace-outcome", "alice", List.of("retail"), "问题", dims(),
                        NOW, "ANSWER_READY\0", null, false, 1, false, 1, 1L, NOW),
                () -> new AnswerTrace("trace-refusal", "alice", List.of("retail"), "问题", dims(),
                        NOW, "REFUSED", "NO\0", false, 1, false, 1, 1L, NOW));
        for (java.util.function.Supplier<AnswerTrace> bad : badTraces) {
            assertThatThrownBy(() -> traceStore.save(bad.get()))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(traceStore.find("trace-user")).isEmpty();
        assertThat(traceStore.find("trace-question")).isEmpty();
        assertThat(traceStore.find("trace-refusal")).isEmpty();
    }

    @Test
    void roundTripsConversationAndContextMetadata() {
        AnswerTrace trace = new AnswerTrace("conv-trace", "alice", List.of("retail"),
                "原问题？", dims(), NOW, "ANSWER_READY", null, false, 1, false, 2, 15L, NOW,
                "conv-1", "msg-1", 4L, "改写问题？", "recent+recall", "llm:2", 2, 30,
                true, false);

        traceStore.save(trace);

        assertThat(traceStore.find("conv-trace")).contains(trace);
    }

    @Test
    void rejectsNulCharactersInConversationMetadata() {
        assertThatThrownBy(() -> traceStore.save(new AnswerTrace("trace-rewritten-nul", "alice",
                List.of("retail"), "问题", dims(), NOW, "ANSWER_READY", null, false, 1, false,
                1, 1L, NOW, "conv-1", "msg-1", 1L, "改写\0问题", "recent", "v1", 1, 1, false,
                false))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> traceStore.save(new AnswerTrace("trace-strategy-nul", "alice",
                List.of("retail"), "问题", dims(), NOW, "ANSWER_READY", null, false, 1, false,
                1, 1L, NOW, "conv-1", "msg-1", 1L, null, "recent\0", "v1", 1, 1, false,
                false))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnswerTrace("trace-conv-nul", "alice", List.of("retail"),
                "问题", dims(), NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW,
                "conv\0", "msg-1", 1L, null, "recent", "v1", 1, 1, false, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void roundTripsEmptyAndNullRecalledSeqs() {
        AnswerTrace withEmpty = new AnswerTrace("recalled-empty", "alice", List.of("retail"),
                "问题？", dims(), NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW,
                "conv-1", "msg-1", 2L, "改写", "recent", "v1", 1, 1, false, false,
                List.of());
        AnswerTrace without = new AnswerTrace("recalled-null", "alice", List.of("retail"),
                "问题？", dims(), NOW, "ANSWER_READY", null, false, 1, false, 1, 1L, NOW);

        traceStore.save(withEmpty);
        traceStore.save(without);

        assertThat(traceStore.find("recalled-empty").orElseThrow().recalledSeqs()).isEmpty();
        assertThat(traceStore.find("recalled-null").orElseThrow().recalledSeqs()).isNull();
    }

    @Test
    void truncatesTimestampsToMicrosecondsOnRoundTrip() {
        Instant asOf = Instant.parse("2026-06-01T00:00:00.123456789Z");
        Instant createdAt = Instant.parse("2026-06-01T00:00:01.987654321Z");
        AnswerTrace trace = new AnswerTrace("nanos-trace", "alice", List.of("retail"),
                "问题？", dims(), asOf, "ANSWER_READY", null, false, 1, false, 1,
                12L, createdAt);

        traceStore.save(trace);

        AnswerTrace loaded = traceStore.find("nanos-trace").orElseThrow();
        assertThat(loaded.asOf()).isEqualTo(asOf.truncatedTo(ChronoUnit.MICROS));
        assertThat(loaded.createdAt()).isEqualTo(createdAt.truncatedTo(ChronoUnit.MICROS));
    }

    private static Map<String, String> dims() {
        return Map.of("product", "A", "region", "GE", "channel", "shop");
    }
}
