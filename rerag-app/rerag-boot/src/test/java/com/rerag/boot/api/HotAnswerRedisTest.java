package com.rerag.boot.api;

import static com.rerag.boot.api.HotAnswerTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Opt-in. No database selection, FLUSHDB or shared keys. Covers actual Redis scripts and TTL. */
@EnabledIfEnvironmentVariable(named = "RERAG_TEST_REDIS_HOST", matches = ".+")
class HotAnswerRedisTest {
    @Test
    void twoIndependentReplicasJoinAndAnExpiredLeaderCannotOverwriteTheSuccessor() throws Exception {
        var config = new RedisStandaloneConfiguration(System.getenv("RERAG_TEST_REDIS_HOST"),
                Integer.parseInt(System.getenv().getOrDefault("RERAG_TEST_REDIS_PORT", "6379")));
        var password = System.getenv("RERAG_TEST_REDIS_PASSWORD_FILE");
        if (password != null) config.setPassword(Files.readString(Path.of(password)).strip());
        var factory = new LettuceConnectionFactory(config);
        factory.afterPropertiesSet();
        var redis = new StringRedisTemplate(factory);
        var tenant = "t61-" + UUID.randomUUID();
        var prefix = "rerag:" + tenant + ":v61:";
        var epoch = new AtomicLong(1);
        var meters = new SimpleMeterRegistry();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = cache(redis, tenant, epoch, Duration.ofSeconds(6), meters);
            var second = cache(redis, tenant, epoch, Duration.ofSeconds(6), meters);
            try (var owner = first.lookup(KEY)) {
                assertThat(owner.hit()).isEmpty();
                var peer = pool.submit(() -> {
                    try (var lookup = second.lookup(KEY)) { return lookup.hit(); }
                });
                var joins = meters.counter("rerag.hot.cache", "event", "join_peer");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while (joins.count() == 0 && System.nanoTime() < deadline) Thread.sleep(10);
                assertThat(joins.count()).isOne();
                owner.publish().accept(ANSWER, TTL);
                assertThat(peer.get(3, TimeUnit.SECONDS)).contains(ANSWER);
            }
            assertThat(second.get(KEY)).contains(ANSWER);
            assertThat(first.size()).isOne();
            assertThat(first.failures() + second.failures()).isZero();
            epoch.incrementAndGet();
            assertThat(second.get(KEY)).isEmpty();
            var next = new com.rerag.service.cache.CacheKey(KEY.question(), KEY.grantedSpaces(),
                    KEY.dimensions(), KEY.asOf(), 2, KEY.pipelineVersion());
            try (var stale = first.lookup(next)) {
                try (var keys = redis.scan(ScanOptions.scanOptions().match(prefix + "2:*:lease").build())) {
                    String lease = keys.next();
                    assertThat(lease).startsWith(prefix);
                    redis.opsForValue().set(lease, "other-owner", TTL);
                    stale.publish().accept(ANSWER, TTL);
                    assertThat(second.get(next)).isEmpty();
                    assertThat(meters.counter("rerag.hot.cache", "event", "lease_lost").count()).isOne();
                }
            }
            try (var keys = redis.scan(ScanOptions.scanOptions().match(prefix + "2:*:lease").build())) {
                assertThat(redis.opsForValue().get(keys.next())).isEqualTo("other-owner");
            }
        } finally {
            try (var keys = redis.scan(ScanOptions.scanOptions().match(prefix + "*").build())) {
                while (keys.hasNext()) {
                    String key = keys.next();
                    if (key.startsWith(prefix)) redis.delete(key);
                }
            } finally {
                factory.destroy();
            }
        }
    }
}
