package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.rerag.service.cache.CacheKey;
import com.rerag.service.cache.CachedAnswer;
import com.rerag.service.config.AnswerCacheProperties;
import com.rerag.service.reasoning.Assessment;
import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.reasoning.ReasoningOutcome;
import com.rerag.service.reasoning.ReasoningResult;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class HotAnswerTest {
    static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    static final Duration TTL = Duration.ofSeconds(30);
    static final CachedAnswer ANSWER = new CachedAnswer("Check LOS [1]", List.of(
            new CachedAnswer.Citation("guide", 1L, "1", "LOS")), NOW);
    static final CacheKey KEY = new CacheKey("LOS 红灯", List.of("care"),
            Map.of("region", "A"), NOW, 1L, "v61");

    private final AtomicLong epoch = new AtomicLong(1);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    static SharedAnswerCache cache(StringRedisTemplate redis, String namespace,
                                   AtomicLong epoch, Duration wait, SimpleMeterRegistry meters) {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForObject(anyString(), eq(Long.class))).thenAnswer(call -> epoch.get());
        return new SharedAnswerCache(redis, db, new ObjectMapper(), namespace, 4, TTL, wait, Optional.of(meters));
    }

    @Test
    void aDelayedPromotionNeverExtendsTtlAndHotEntriesSurviveEviction() {
        AtomicLong nanos = new AtomicLong();
        HotAnswerWindow window = new HotAnswerWindow(2, TTL, nanos::get);
        window.put("A", ANSWER, 0, 10);
        window.put("B", ANSWER, 0, 10);
        assertThat(window.get("A")).isEqualTo(ANSWER);
        window.put("C", ANSWER, 0, 10);
        assertThat(window.get("B")).isNull();
        nanos.set(10_000_000);
        assertThat(window.get("A")).isNull();
        window.put("C", ANSWER, 0, 8);
        assertThat(window.get("C")).isNull();
    }

    private SharedAnswerCache offline(Duration timeout) {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), anyString()))
                .thenThrow(new IllegalStateException("redis offline"));
        return cache(redis, "test", epoch, timeout, meters);
    }

    @Test
    void cancellationAndWaitTimeoutNeverStealOrPublishAnotherCallersWork() {
        var cache = offline(Duration.ofMillis(20));
        try (var owner = cache.lookup(KEY)) {
            assertThatThrownBy(() -> cache.lookup(KEY)).isInstanceOf(ResponseStatusException.class)
                    .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode().value()).isEqualTo(429));
        }
        try (var retry = cache.lookup(KEY)) {
            assertThat(retry.hit()).isEmpty();
            retry.publish().accept(ANSWER, TTL);
        }
        assertThat(cache.get(KEY)).contains(ANSWER);
        epoch.incrementAndGet();
        assertThat(cache.get(KEY)).isEmpty();
    }

    @Test
    void oneGraphCallAndFreshTraceIdsForTwoCallersEvenDuringRedisOutage() throws Exception {
        var cache = offline(Duration.ofSeconds(8));
        var graph = mock(ReasoningGraph.class);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var service = new AnswerService(graph, actor -> Optional.of(Set.of("care")),
                new AnswerRequestMapper(clock), new AnswerResponseMapper(), cache, cache,
                null, AnswerMetrics.disabled(), clock, new AnswerCacheProperties(TTL, "v61"));
        var request = new AnswerRequest(KEY.question(), KEY.dimensions(), NOW.toString());
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var hit = new EvidenceHit("guide", 1, "1", "Check LOS", KEY.dimensions(),
                NOW.minusSeconds(1), NOW.plusSeconds(1), TrustLevel.OFFICIAL);
        when(graph.run(any())).thenAnswer(call -> {
            entered.countDown();
            assertThat(finish.await(6, TimeUnit.SECONDS)).isTrue();
            return new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1, List.of(),
                    List.of(new Assessment.Sufficient(List.of(hit))), List.of(hit),
                    "Check LOS [e1]", null, false, null);
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> service.answer("A", request));
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            var other = pool.submit(() -> service.answer("B", request));
            try {
                var joined = meters.counter("rerag.hot.cache", "event", "join_local");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while (joined.count() == 0 && System.nanoTime() < deadline) Thread.sleep(5);
                assertThat(joined.count()).isOne();
            } finally {
                finish.countDown();
            }
            var a = first.get(5, TimeUnit.SECONDS);
            var b = other.get(5, TimeUnit.SECONDS);
            assertThat(a.cached()).isFalse();
            assertThat(b.cached()).isTrue();
            assertThat(b.traceId()).isNotEqualTo(a.traceId());
            assertThat(b.citations()).isEqualTo(a.citations());
            verify(graph).run(any());
        }
    }
}
