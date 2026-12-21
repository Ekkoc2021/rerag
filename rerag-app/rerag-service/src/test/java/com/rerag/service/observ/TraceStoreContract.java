package com.rerag.service.observ;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Shared behavioral contract for bounded {@link TraceStore} implementations. */
public abstract class TraceStoreContract {

    protected static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    protected abstract TraceStore store();

    /** Retention bound configured for the store under test. */
    protected abstract int maxEntries();

    @Test
    void savesAndFindsATraceById() {
        AnswerTrace trace = trace("trace-1", NOW);

        store().save(trace);

        assertThat(store().find("trace-1")).contains(trace);
    }

    @Test
    void anUnknownTraceIdIsEmpty() {
        assertThat(store().find("missing")).isEmpty();
    }

    @Test
    void savingTheSameTraceIdReplacesTheStoredTrace() {
        AnswerTrace first = trace("trace-1", NOW);
        AnswerTrace replacement = new AnswerTrace("trace-1", "alice", List.of("retail"),
                "更新后的问题？", Map.of("product", "A", "region", "GE", "channel", "shop"),
                NOW, "REFUSED", "NO_EVIDENCE",
                true, 2, true, 0, 42L, NOW.plusSeconds(30));

        store().save(first);
        store().save(replacement);

        assertThat(store().find("trace-1")).contains(replacement);
    }

    @Test
    void roundTripsNullableFieldsAndSpecialKnowledgeSpaceNames() {
        AnswerTrace trace = new AnswerTrace("trace-special", "alice",
                List.of("retail,west", "quoted\"space", "line\nbreak", "back\\slash"),
                "问题", Map.of("region", "GE", "channel", "shop"), NOW, "ANSWER_READY", null,
                true, 0, true, 0, 0L, NOW);

        store().save(trace);

        assertThat(store().find("trace-special")).contains(trace);
    }

    @Test
    void roundTripsGenericDimensionsIncludingChineseValues() {
        AnswerTrace trace = new AnswerTrace("trace-generic", "alice", List.of("travel"),
                "差旅标准？", Map.of("city", "第比利斯", "employeeLevel", "gold"), NOW,
                "ANSWER_READY", null, false, 1, false, 1, 3L, NOW);

        store().save(trace);

        assertThat(store().find("trace-generic")).contains(trace);
        assertThat(store().find("trace-generic").orElseThrow().dimensions())
                .containsEntry("city", "第比利斯").containsEntry("employeeLevel", "gold");
    }

    @Test
    void evictsTheOldestEntryWhenTheBoundIsExceeded() {
        int bound = maxEntries();
        for (int i = 1; i <= bound + 1; i++) {
            store().save(trace("trace-" + i, NOW.plusSeconds(i)));
        }

        assertThat(store().find("trace-1")).isEmpty();
        assertThat(store().find("trace-" + bound)).isPresent();
        assertThat(store().find("trace-" + (bound + 1))).isPresent();
    }

    @Test
    void replacingAnExistingTraceDoesNotEvictAnotherEntry() {
        int bound = maxEntries();
        for (int i = 1; i <= bound; i++) {
            store().save(trace("trace-" + i, NOW.plusSeconds(i)));
        }
        AnswerTrace replacement = new AnswerTrace("trace-1", "alice", List.of("retail"),
                "替换的问题？", Map.of("product", "A", "region", "GE", "channel", "shop"),
                NOW, "REFUSED", "NO_EVIDENCE",
                false, 1, false, 0, 5L, NOW.plusSeconds(1));

        store().save(replacement);

        assertThat(store().find("trace-1")).contains(replacement);
        assertThat(store().find("trace-" + bound)).isPresent();
    }

    protected static AnswerTrace trace(String traceId, Instant createdAt) {
        return new AnswerTrace(traceId, "alice", List.of("retail"), "A 套餐价格？",
                Map.of("product", "A", "region", "GE", "channel", "shop"),
                NOW, "ANSWER_READY", null, false, 1, false, 1, 12L, createdAt);
    }

    @Test
    void roundTripsRecalledSeqs() {
        AnswerTrace trace = new AnswerTrace("trace-recalled-seqs", "alice", List.of("retail"),
                "问题", Map.of("product", "A", "region", "GE", "channel", "shop"), NOW,
                "ANSWER_READY", null, false, 1, false, 2, 15L, NOW, "conv-1", "msg-1", 4L,
                "改写问题？", "recent+recall", "llm:2", 2, 30, false, true,
                List.of(1L, 5L));

        store().save(trace);

        assertThat(store().find("trace-recalled-seqs")).contains(trace);
        assertThat(store().find("trace-recalled-seqs").orElseThrow().recalledSeqs())
                .containsExactly(1L, 5L);
    }
}
