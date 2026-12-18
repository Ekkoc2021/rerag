package com.rerag.service.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class InMemoryAnswerCacheTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final String PIPELINE = "pipeline-v1";

    private final InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();
    private final MutableClock clock = new MutableClock(NOW);

    @Test
    void servesAStoredEntryUntilItsTtlExpires() {
        InMemoryAnswerCache cache = new InMemoryAnswerCache(10, epoch, clock);
        CacheKey key = key("价格", 0);
        CachedAnswer answer = answer("30 GEL");

        cache.put(key, answer, Duration.ofSeconds(10));

        assertThat(cache.get(key)).contains(answer);
        clock.advance(Duration.ofSeconds(9));
        assertThat(cache.get(key)).contains(answer);
        clock.advance(Duration.ofSeconds(1));
        assertThat(cache.get(key)).isEmpty();
        assertThat(cache.size()).isZero();
    }

    @Test
    void evictsTheLeastRecentlyUsedEntryWhenFull() {
        InMemoryAnswerCache cache = new InMemoryAnswerCache(2, epoch, clock);
        CacheKey first = key("first", 0);
        CacheKey second = key("second", 0);
        CacheKey third = key("third", 0);
        cache.put(first, answer("1"), Duration.ofHours(1));
        cache.put(second, answer("2"), Duration.ofHours(1));

        // Touch the first entry so the second becomes the least recently used one.
        assertThat(cache.get(first)).isPresent();
        cache.put(third, answer("3"), Duration.ofHours(1));

        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.get(first)).isPresent();
        assertThat(cache.get(second)).isEmpty();
        assertThat(cache.get(third)).isPresent();
    }

    @Test
    void treatsAnEntryFromAnOlderEpochAsAMissAndPrunesIt() {
        InMemoryAnswerCache cache = new InMemoryAnswerCache(10, epoch, clock);
        CacheKey key = key("价格", 0);
        cache.put(key, answer("30 GEL"), Duration.ofHours(1));

        epoch.bump();

        assertThat(cache.get(key)).isEmpty();
        assertThat(cache.size()).isZero();
    }

    @Test
    void invalidateAllRemovesEveryEntry() {
        InMemoryAnswerCache cache = new InMemoryAnswerCache(10, epoch, clock);
        cache.put(key("a", 0), answer("1"), Duration.ofHours(1));
        cache.put(key("b", 0), answer("2"), Duration.ofHours(1));

        cache.invalidateAll();

        assertThat(cache.size()).isZero();
    }

    @Test
    void rejectsNonPositiveTtl() {
        InMemoryAnswerCache cache = new InMemoryAnswerCache(10, epoch, clock);

        assertThatThrownBy(() -> cache.put(key("价格", 0), answer("30 GEL"), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cache.put(key("价格", 0), answer("30 GEL"),
                Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static CacheKey key(String question, long epoch) {
        return CacheKey.from(new com.rerag.service.reasoning.ReasoningRequest(question,
                new com.rerag.service.reasoning.RequestScope(
                        Map.of("product", "A", "region", "GE", "channel", "shop"), NOW,
                        Set.of("retail"))), epoch, PIPELINE).orElseThrow();
    }

    private static CachedAnswer answer(String text) {
        return new CachedAnswer("价格是 " + text + " [1]。",
                List.of(new CachedAnswer.Citation("chunk-1", 1, "anchor#1", text)), NOW);
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException("fixed test clock");
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
