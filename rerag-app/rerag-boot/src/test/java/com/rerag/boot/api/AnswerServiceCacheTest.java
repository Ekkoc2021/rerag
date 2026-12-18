package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.InMemoryAnswerCache;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.config.AnswerCacheProperties;
import com.rerag.service.reasoning.Assessment;
import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.reasoning.ReasoningOutcome;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.ReasoningResult;
import com.rerag.service.reasoning.RefusalReason;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnswerServiceCacheTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AnswerCacheProperties CACHE_PROPERTIES =
            new AnswerCacheProperties(Duration.ofHours(1), "pipeline-v1");
    private static final EvidenceHit HIT = new EvidenceHit("chunk-1", 1, "anchor#1", "30 GEL",
            Map.of("product", "A", "region", "GE", "channel", "shop"),
            NOW.minusSeconds(3600), NOW.plusSeconds(3600), TrustLevel.OFFICIAL);
    private static final UserGrantResolver RESOLVER = userId -> Optional.of(
            "bob".equals(userId) ? Set.of("private") : Set.of("retail"));

    private final InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();
    private final InMemoryAnswerCache cache = new InMemoryAnswerCache(100, epoch, CLOCK);
    private final ReasoningGraph graph = mock(ReasoningGraph.class);
    private AnswerService service;

    @BeforeEach
    void setUp() {
        service = new AnswerService(graph, RESOLVER, new AnswerRequestMapper(CLOCK),
                new AnswerResponseMapper(), cache, epoch, null, AnswerMetrics.disabled(), CLOCK,
                CACHE_PROPERTIES);
        when(graph.run(any(ReasoningRequest.class))).thenReturn(answerReady());
    }

    @Test
    void aSecondIdenticalRequestIsServedFromTheCache() {
        AnswerResponse first = service.answer("alice",
                request("A 套餐价格？", "A", "GE", "shop", null));
        AnswerResponse second = service.answer("alice",
                request("A 套餐价格？", "A", "GE", "shop", null));

        assertThat(first.cached()).isFalse();
        assertThat(second.cached()).isTrue();
        assertThat(second.outcome()).isEqualTo("ANSWER_READY");
        assertThat(second.answer()).isEqualTo(first.answer());
        assertThat(second.citations()).isEqualTo(first.citations());
        assertThat(cache.size()).isEqualTo(1);
        verify(graph, times(1)).run(any(ReasoningRequest.class));
    }

    @Test
    void differentGrantedSpacesDoNotShareAnEntry() {
        service.answer("alice", request("A 套餐价格？", "A", "GE", "shop", null));
        AnswerResponse other = service.answer("bob",
                request("A 套餐价格？", "A", "GE", "shop", null));

        assertThat(other.cached()).isFalse();
        assertThat(cache.size()).isEqualTo(2);
        verify(graph, times(2)).run(any(ReasoningRequest.class));
    }

    @Test
    void differentProductRegionOrChannelDoNotShareAnEntry() {
        service.answer("alice", request("价格", "A", "GE", "shop", null));
        service.answer("alice", request("价格", "B", "GE", "shop", null));
        service.answer("alice", request("价格", "A", "US", "shop", null));
        service.answer("alice", request("价格", "A", "GE", "online", null));

        verify(graph, times(4)).run(any(ReasoningRequest.class));
        assertThat(cache.size()).isEqualTo(4);
    }

    @Test
    void laterAsOfOnTheSameUtcDateRunsTheGraphAgain() {
        service.answer("alice", request("价格", "A", "GE", "shop", "2026-06-01T09:00:00Z"));
        when(graph.run(any(ReasoningRequest.class))).thenReturn(refused());

        AnswerResponse afternoon = service.answer("alice",
                request("价格", "A", "GE", "shop", "2026-06-01T15:00:00Z"));

        assertThat(afternoon.cached()).isFalse();
        assertThat(afternoon.outcome()).isEqualTo("REFUSED");
        verify(graph, times(2)).run(any(ReasoningRequest.class));
    }

    @Test
    void equivalentOffsetsForTheSameInstantHitTheSameEntry() {
        service.answer("alice", request("价格", "A", "GE", "shop", "2026-06-01T12:00:00.123456789Z"));
        AnswerResponse sameInstant = service.answer("alice",
                request("价格", "A", "GE", "shop", "2026-06-01T16:00:00.123456789+04:00"));

        assertThat(sameInstant.cached()).isTrue();
        verify(graph).run(any(ReasoningRequest.class));
    }

    @Test
    void aRefusalIsNotCached() {
        when(graph.run(any(ReasoningRequest.class))).thenReturn(refused());

        AnswerResponse first = service.answer("alice",
                request("价格", "A", "GE", "shop", null));
        AnswerResponse second = service.answer("alice",
                request("价格", "A", "GE", "shop", null));

        assertThat(first.cached()).isFalse();
        assertThat(second.cached()).isFalse();
        assertThat(second.outcome()).isEqualTo("REFUSED");
        assertThat(cache.size()).isZero();
        verify(graph, times(2)).run(any(ReasoningRequest.class));
    }

    @Test
    void aDegradedAnswerIsNotCached() {
        when(graph.run(any(ReasoningRequest.class))).thenReturn(degradedAnswer());

        AnswerResponse first = service.answer("alice",
                request("价格", "A", "GE", "shop", null));
        AnswerResponse second = service.answer("alice",
                request("价格", "A", "GE", "shop", null));

        assertThat(first.cached()).isFalse();
        assertThat(second.cached()).isFalse();
        assertThat(second.degraded()).isTrue();
        assertThat(cache.size()).isZero();
        verify(graph, times(2)).run(any(ReasoningRequest.class));
    }

    @Test
    void anEscalationIsNotCached() {
        when(graph.run(any(ReasoningRequest.class))).thenReturn(escalated());

        AnswerResponse first = service.answer("alice",
                request("合同解除后如何赔偿？", "A", "GE", "shop", null));
        AnswerResponse second = service.answer("alice",
                request("合同解除后如何赔偿？", "A", "GE", "shop", null));

        assertThat(first.cached()).isFalse();
        assertThat(second.cached()).isFalse();
        assertThat(second.outcome()).isEqualTo("ESCALATED");
        assertThat(cache.size()).isZero();
        verify(graph, times(2)).run(any(ReasoningRequest.class));
    }

    @Test
    void aShrunkGrantSetDoesNotHitTheEntryStoredForTheWiderSet() {
        AtomicReference<Set<String>> grants = new AtomicReference<>(
                Set.of("retail", "private"));
        UserGrantResolver shrinkingResolver = userId -> Optional.of(grants.get());
        AnswerService shrinkingService = new AnswerService(graph, shrinkingResolver,
                new AnswerRequestMapper(CLOCK), new AnswerResponseMapper(), cache, epoch, null,
                AnswerMetrics.disabled(), CLOCK, CACHE_PROPERTIES);

        AnswerResponse first = shrinkingService.answer("alice",
                request("价格", "A", "GE", "shop", null));
        grants.set(Set.of("retail"));
        AnswerResponse second = shrinkingService.answer("alice",
                request("价格", "A", "GE", "shop", null));

        assertThat(first.cached()).isFalse();
        assertThat(second.cached()).isFalse();
        assertThat(cache.size()).isEqualTo(2);
        verify(graph, times(2)).run(any(ReasoningRequest.class));
    }

    @Test
    void storesEntriesWithTheConfiguredTtl() {
        Duration configuredTtl = Duration.ofMinutes(7);
        AnswerCache recordingCache = mock(AnswerCache.class);
        AnswerService configuredService = new AnswerService(graph, RESOLVER,
                new AnswerRequestMapper(CLOCK), new AnswerResponseMapper(), recordingCache, epoch,
                null, AnswerMetrics.disabled(), CLOCK,
                new AnswerCacheProperties(configuredTtl, "pipeline-v1"));

        configuredService.answer("alice", request("价格", "A", "GE", "shop", null));

        verify(recordingCache).put(any(), any(), eq(configuredTtl));
    }

    @Test
    void answersNormallyWhenNoCacheIsWired() {
        AnswerService uncached = new AnswerService(graph, RESOLVER,
                new AnswerRequestMapper(CLOCK), new AnswerResponseMapper(), null, null, null,
                AnswerMetrics.disabled(), CLOCK, CACHE_PROPERTIES);

        AnswerResponse response = uncached.answer("alice",
                request("价格", "A", "GE", "shop", null));

        assertThat(response.cached()).isFalse();
        verify(graph, times(1)).run(any(ReasoningRequest.class));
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

    private static ReasoningResult escalated() {
        return new ReasoningResult(ReasoningOutcome.ESCALATED, RefusalReason.OUT_OF_SCOPE, null,
                0, List.of(), List.of(), List.of(), null, null, false, null);
    }

    private static ReasoningResult degradedAnswer() {
        return new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1, List.of(),
                List.of(new Assessment.Sufficient(List.of(HIT))), List.of(HIT),
                "价格是 30 GEL [e1]。", null, true, "PLANNER_CONTRACT_VIOLATION");
    }

    private static AnswerRequest request(String question, String productCode, String region,
                                         String channel, String asOf) {
        return new AnswerRequest(question,
                Map.of("product", productCode, "region", region, "channel", channel), asOf);
    }
}
