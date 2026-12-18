package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rerag.service.cache.InMemoryAnswerCache;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.config.AnswerCacheProperties;
import com.rerag.service.observ.AnswerTrace;
import com.rerag.service.observ.InMemoryTraceStore;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.reasoning.Assessment;
import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.reasoning.ReasoningOutcome;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.ReasoningResult;
import com.rerag.service.reasoning.RefusalReason;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.RetrievalUnavailableException;
import com.rerag.service.retrieval.TrustLevel;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.search.Search;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Trace capture, Micrometer counters and the fail-open trace-store boundary. */
class AnswerServiceTraceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AnswerCacheProperties CACHE_PROPERTIES =
            new AnswerCacheProperties(Duration.ofHours(1), "pipeline-v1");
    private static final EvidenceHit HIT = new EvidenceHit("chunk-1", 1, "anchor#1", "30 GEL",
            Map.of("product", "A", "region", "GE", "channel", "shop"),
            NOW.minusSeconds(3600), NOW.plusSeconds(3600), TrustLevel.OFFICIAL);
    private static final UserGrantResolver RESOLVER = userId -> Optional.of(Set.of("retail"));

    private final ReasoningGraph graph = mock(ReasoningGraph.class);
    private final InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();
    private final InMemoryAnswerCache cache = new InMemoryAnswerCache(100, epoch, CLOCK);
    private final InMemoryTraceStore traceStore = new InMemoryTraceStore(100);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private AnswerService service;

    @BeforeEach
    void setUp() {
        service = service(traceStore, new AnswerMetrics(registry));
        when(graph.run(any(ReasoningRequest.class))).thenReturn(answerReady());
    }

    @Test
    void aFreshAnswerIsRecordedWithItsRequestScopeAndOutcome() {
        AnswerResponse response = service.answer("alice", request("价格？"));

        assertThat(response.traceId()).isNotBlank();
        AnswerTrace trace = traceStore.find(response.traceId()).orElseThrow();
        assertThat(trace.userId()).isEqualTo("alice");
        assertThat(trace.knowledgeSpaces()).containsExactly("retail");
        assertThat(trace.question()).isEqualTo("价格？");
        assertThat(trace.dimensions()).containsEntry("product", "A")
                .containsEntry("region", "GE").containsEntry("channel", "shop");
        assertThat(trace.asOf()).isEqualTo(NOW);
        assertThat(trace.outcome()).isEqualTo("ANSWER_READY");
        assertThat(trace.refusalReason()).isNull();
        assertThat(trace.degraded()).isFalse();
        assertThat(trace.rounds()).isEqualTo(1);
        assertThat(trace.cached()).isFalse();
        assertThat(trace.citationCount()).isEqualTo(1);
        assertThat(trace.durationMillis()).isGreaterThanOrEqualTo(0);
        assertThat(trace.createdAt()).isEqualTo(NOW);

        assertThat(count("rerag.answers.total")).isEqualTo(1);
        assertThat(count("rerag.answers.cached")).isZero();
        assertThat(count("rerag.answers.degraded")).isZero();
        assertThat(timer("rerag.answers.duration").count()).isEqualTo(1);
    }

    @Test
    void aCacheHitIsRecordedAsCachedWithZeroRoundsAndDoesNotRunTheGraphAgain() {
        AnswerResponse first = service.answer("alice", request("价格？"));
        AnswerResponse second = service.answer("alice", request("价格？"));

        assertThat(second.cached()).isTrue();
        assertThat(second.traceId()).isNotEqualTo(first.traceId());
        AnswerTrace trace = traceStore.find(second.traceId()).orElseThrow();
        assertThat(trace.cached()).isTrue();
        assertThat(trace.rounds()).isZero();
        assertThat(trace.outcome()).isEqualTo("ANSWER_READY");
        assertThat(trace.citationCount()).isEqualTo(1);
        verify(graph, times(1)).run(any(ReasoningRequest.class));
        assertThat(count("rerag.answers.total")).isEqualTo(2);
        assertThat(count("rerag.answers.cached")).isEqualTo(1);
    }

    @Test
    void aRefusalIsRecordedWithItsStableReasonAndNoCitations() {
        when(graph.run(any(ReasoningRequest.class))).thenReturn(refused());

        AnswerResponse response = service.answer("alice", request("价格？"));

        AnswerTrace trace = traceStore.find(response.traceId()).orElseThrow();
        assertThat(trace.outcome()).isEqualTo("REFUSED");
        assertThat(trace.refusalReason()).isEqualTo("NO_EVIDENCE");
        assertThat(trace.citationCount()).isZero();
        assertThat(count("rerag.answers.refused", "reason", "NO_EVIDENCE")).isEqualTo(1);
    }

    @Test
    void aDegradedAnswerIsRecordedAndCounted() {
        when(graph.run(any(ReasoningRequest.class))).thenReturn(degradedAnswer());

        AnswerResponse response = service.answer("alice", request("价格？"));

        assertThat(traceStore.find(response.traceId()).orElseThrow().degraded()).isTrue();
        assertThat(count("rerag.answers.degraded")).isEqualTo(1);
    }

    @Test
    void aFailingTraceStoreIsCountedAndDoesNotBreakTheAnswer() {
        TraceStore failingStore = mock(TraceStore.class);
        doThrow(new IllegalStateException("trace backend down")).when(failingStore)
                .save(any(AnswerTrace.class));
        AnswerService failOpen = service(failingStore, new AnswerMetrics(registry));

        AnswerResponse response = failOpen.answer("alice", request("价格？"));

        assertThat(response.outcome()).isEqualTo("ANSWER_READY");
        assertThat(response.traceId()).isNotBlank();
        assertThat(count("rerag.answers.total")).isEqualTo(1);
        assertThat(count("rerag.traces.failed")).isEqualTo(1);
    }

    @Test
    void aReasoningFailureIsCountedAndPropagatedWithoutATrace() {
        TraceStore unusedStore = mock(TraceStore.class);
        AnswerService failing = service(RESOLVER, unusedStore, new AnswerMetrics(registry));
        when(graph.run(any(ReasoningRequest.class)))
                .thenThrow(new RetrievalUnavailableException("backend down",
                        new IllegalStateException("root cause")));

        assertThatThrownBy(() -> failing.answer("alice", request("价格？")))
                .isInstanceOf(RetrievalUnavailableException.class);

        assertThat(count("rerag.answers.errors")).isEqualTo(1);
        assertThat(count("rerag.answers.total")).isEqualTo(1);
        assertThat(timer("rerag.answers.duration").count()).isEqualTo(1);
        verify(unusedStore, never()).save(any(AnswerTrace.class));
    }

    @Test
    void anEmptyGrantSetCountsAsUnauthorizedNotAsAnError() {
        TraceStore unusedStore = mock(TraceStore.class);
        AnswerService forbidden = service(userId -> Optional.of(Set.of()), unusedStore,
                new AnswerMetrics(registry));

        assertThatThrownBy(() -> forbidden.answer("alice", request("价格？")))
                .isInstanceOf(UserNotAuthorizedException.class);

        assertThat(count("rerag.answers.unauthorized")).isEqualTo(1);
        assertThat(count("rerag.answers.errors")).isZero();
        verify(unusedStore, never()).save(any(AnswerTrace.class));
    }

    @Test
    void aMissingOrBlankIdentityIsRejectedAtTheEntryAndCountedAsUnauthorized() {
        AnswerService withoutIdentity = service(userId -> Optional.of(Set.of("retail")),
                traceStore, new AnswerMetrics(registry));

        assertThatThrownBy(() -> withoutIdentity.answer(null, request("价格？")))
                .isInstanceOf(UserNotAuthorizedException.class);
        assertThatThrownBy(() -> withoutIdentity.answer("   ", request("价格？")))
                .isInstanceOf(UserNotAuthorizedException.class);

        assertThat(count("rerag.answers.unauthorized")).isEqualTo(2);
        assertThat(count("rerag.answers.errors")).isZero();
        verify(graph, never()).run(any(ReasoningRequest.class));
    }

    @Test
    void theIdentityIsStrippedBeforeResolutionAndTraceCapture() {
        AtomicReference<String> resolved = new AtomicReference<>();
        UserGrantResolver capturing = userId -> {
            resolved.set(userId);
            return Optional.of(Set.of("retail"));
        };
        AnswerService stripping = service(capturing, traceStore, new AnswerMetrics(registry));

        AnswerResponse response = stripping.answer("  alice  ", request("价格？"));

        assertThat(resolved.get()).isEqualTo("alice");
        assertThat(traceStore.find(response.traceId()).orElseThrow().userId())
                .isEqualTo("alice");
    }

    @Test
    void anEscalationIsTracedAndCountedWithItsOutOfScopeReason() {
        when(graph.run(any(ReasoningRequest.class))).thenReturn(escalated());

        AnswerResponse response = service.answer("alice", request("合同解除后如何赔偿？"));

        AnswerTrace trace = traceStore.find(response.traceId()).orElseThrow();
        assertThat(trace.outcome()).isEqualTo("ESCALATED");
        assertThat(trace.refusalReason()).isEqualTo("OUT_OF_SCOPE");
        assertThat(trace.citationCount()).isZero();
        assertThat(count("rerag.answers.refused", "reason", "OUT_OF_SCOPE")).isEqualTo(1);
    }

    @Test
    void theTimerAndTheTracesUseTheSameMeasuredDuration() {
        AnswerResponse first = service.answer("alice", request("价格？"));
        AnswerResponse second = service.answer("alice", request("价格？"));

        long traceMillis = traceStore.find(first.traceId()).orElseThrow().durationMillis()
                + traceStore.find(second.traceId()).orElseThrow().durationMillis();
        Timer duration = timer("rerag.answers.duration");

        assertThat(duration.count()).isEqualTo(2);
        assertThat(duration.totalTime(TimeUnit.NANOSECONDS))
                .isGreaterThanOrEqualTo(traceMillis * 1_000_000L);
    }

    @Test
    void aBrokenMeterRegistryDoesNotBreakTheAnswer() {
        AnswerService metricsDown = service(traceStore, new AnswerMetrics(new BrokenMeterRegistry()));

        AnswerResponse response = metricsDown.answer("alice", request("价格？"));

        assertThat(response.outcome()).isEqualTo("ANSWER_READY");
        assertThat(response.traceId()).isNotBlank();
    }

    @Test
    void answersNormallyWhenMetricsAreDisabled() {
        AnswerService withoutMetrics = service(traceStore, AnswerMetrics.disabled());

        AnswerResponse response = withoutMetrics.answer("alice", request("价格？"));

        assertThat(response.outcome()).isEqualTo("ANSWER_READY");
    }

    private AnswerService service(TraceStore store, AnswerMetrics metrics) {
        return service(RESOLVER, store, metrics);
    }

    private AnswerService service(UserGrantResolver resolver, TraceStore store,
                                   AnswerMetrics metrics) {
        return new AnswerService(graph, resolver, new AnswerRequestMapper(CLOCK),
                new AnswerResponseMapper(), cache, epoch, store, metrics, CLOCK,
                CACHE_PROPERTIES);
    }

    private double count(String name, String... tags) {
        Search search = registry.find(name);
        for (int index = 0; index + 1 < tags.length; index += 2) {
            search = search.tag(tags[index], tags[index + 1]);
        }
        Counter counter = search.counter();
        return counter == null ? 0 : counter.count();
    }

    private Timer timer(String name) {
        return registry.get(name).timer();
    }

    private static ReasoningResult answerReady() {
        return new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1, List.of(),
                List.of(new Assessment.Sufficient(List.of(HIT))), List.of(HIT),
                "价格是 30 GEL [e1]。", null, false, null);
    }

    private static ReasoningResult refused() {
        return new ReasoningResult(ReasoningOutcome.REFUSED, RefusalReason.NO_EVIDENCE, null,
                1, List.of(), List.of(), List.of(), null, null, false, null);
    }

    private static ReasoningResult degradedAnswer() {
        return new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1, List.of(),
                List.of(new Assessment.Sufficient(List.of(HIT))), List.of(HIT),
                "价格是 30 GEL [e1]。", null, true, "PLANNER_CONTRACT_VIOLATION");
    }

    private static ReasoningResult escalated() {
        return new ReasoningResult(ReasoningOutcome.ESCALATED, RefusalReason.OUT_OF_SCOPE, null,
                0, List.of(), List.of(), List.of(), null, null, false, null);
    }

    private static AnswerRequest request(String question) {
        return new AnswerRequest(question,
                Map.of("product", "A", "region", "GE", "channel", "shop"), null);
    }

    /** Fails every meter lookup so the fail-open boundary is exercised. */
    private static final class BrokenMeterRegistry extends SimpleMeterRegistry {

        @Override
        public Counter counter(String name, String... tags) {
            throw new IllegalStateException("metrics backend down");
        }

        @Override
        public Timer timer(String name, String... tags) {
            throw new IllegalStateException("metrics backend down");
        }
    }
}
