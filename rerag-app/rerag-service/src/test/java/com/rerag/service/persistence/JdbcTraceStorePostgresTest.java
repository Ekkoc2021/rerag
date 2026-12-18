package com.rerag.service.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.observ.AnswerTrace;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.observ.TraceStoreContract;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@Tag("postgres")
@EnabledIfEnvironmentVariable(named = "RERAG_PG_URL", matches = "(?s).*\\S.*")
@SpringJUnitConfig(PostgresPersistenceTestConfig.class)
@TestPropertySource(properties = {
        "rerag.persistence.mode=jdbc",
        "rerag.persistence.trace-max-rows=2"
})
class JdbcTraceStorePostgresTest extends TraceStoreContract {

    private static final int MAX_ENTRIES = 2;

    @Autowired
    private TraceStore traceStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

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
    void concurrentFirstSaveSucceeds() throws Exception {
        for (int i = 0; i < 4; i++) {
            AnswerTrace trace = trace("pg-first-trace-" + i, NOW.plusSeconds(i));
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

        assertThatThrownBy(() -> traceStore.save(new AnswerTrace("trace\0id", "alice",
                List.of("retail"), "问题", dims(), NOW, "ANSWER_READY", null,
                false, 1, false, 1, 1L, NOW)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> traceStore.save(new AnswerTrace("trace-user", "alice\0",
                List.of("retail"), "问题", dims(), NOW, "ANSWER_READY", null,
                false, 1, false, 1, 1L, NOW)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void truncatesTimestampsToMicrosecondsOnRoundTrip() {
        Instant asOf = Instant.parse("2026-06-01T00:00:00.123456789Z");
        Instant createdAt = Instant.parse("2026-06-01T00:00:01.987654321Z");
        AnswerTrace trace = new AnswerTrace("pg-nanos-trace", "alice", List.of("retail"),
                "问题？", dims(), asOf, "ANSWER_READY", null, false, 1, false, 1,
                12L, createdAt);

        traceStore.save(trace);

        AnswerTrace loaded = traceStore.find("pg-nanos-trace").orElseThrow();
        assertThat(loaded.asOf()).isEqualTo(asOf.truncatedTo(ChronoUnit.MICROS));
        assertThat(loaded.createdAt()).isEqualTo(createdAt.truncatedTo(ChronoUnit.MICROS));
    }

    private static Map<String, String> dims() {
        return Map.of("product", "A", "region", "GE", "channel", "shop");
    }
}
