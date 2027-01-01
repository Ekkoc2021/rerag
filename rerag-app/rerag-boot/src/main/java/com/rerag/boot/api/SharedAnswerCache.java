package com.rerag.boot.api;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.CacheKey;
import com.rerag.service.cache.CachedAnswer;
import com.rerag.service.cache.KnowledgeEpoch;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/**
 * PostgreSQL owns the knowledge generation. L1 and Redis store only verified public
 * answers. A flight owns one fill, never another caller's servlet, trace or SSE stream.
 */
@Component
@Primary
@ConditionalOnProperty(name="rerag.shared-cache", havingValue="true")
public final class SharedAnswerCache implements AnswerCache, KnowledgeEpoch {
    // The answer and its lease share one Redis Cluster hash slot. Never split GET/PTTL
    // or SET NX/GET into separate calls: another replica may publish in between.
    private static final DefaultRedisScript<String> LOOKUP = new DefaultRedisScript<>("""
            local value = redis.call('get', KEYS[1])
            if value then return redis.call('pttl', KEYS[1]) .. ':' .. value end
            if ARGV[1] == '' then return 'MISS' end
            if redis.call('set', KEYS[2], ARGV[1], 'NX', 'PX', 45000) then return 'OWNER' end
            return 'WAIT'
            """, String.class);
    private static final DefaultRedisScript<Long> PUBLISH = new DefaultRedisScript<>("""
            if ARGV[1] ~= '' and redis.call('get', KEYS[2]) ~= ARGV[1] then return 0 end
            redis.call('set', KEYS[1], ARGV[2], 'PX', ARGV[3])
            return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>("""
            if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final String namespace;
    private final HotAnswerWindow local;
    private final long maxWaitNanos;
    private final MeterRegistry registry;
    private final ConcurrentHashMap<String, CountDownLatch> flights = new ConcurrentHashMap<>();
    private final LongAdder errors = new LongAdder();
    private final LongAdder hits = new LongAdder();

    @Autowired
    public SharedAnswerCache(StringRedisTemplate redis, JdbcTemplate db, ObjectMapper json,
            @Value("${rerag.deployment}") String deployment,
            @Value("${rerag.answer-cache.local-entries:256}") int entries,
            @Value("${rerag.answer-cache.local-ttl:10s}") Duration ttl,
            @Value("${rerag.answer-cache.join-timeout:8s}") Duration wait,
            Optional<MeterRegistry> registry) {
        if (!deployment.matches("[a-z0-9-]{1,40}")) throw new IllegalArgumentException("Deployment name");
        if (wait.isNegative() || wait.isZero() || wait.compareTo(Duration.ofSeconds(30)) > 0)
            throw new IllegalArgumentException("Cache join timeout must be in (0, 30s]");
        this.namespace = "rerag:" + deployment + ":v61:";
        this.db = db;
        this.redis = redis;
        this.json = json;
        this.local = new HotAnswerWindow(entries, ttl, System::nanoTime);
        this.maxWaitNanos = wait.toNanos();
        this.registry = registry.orElse(null);
        db.execute("create table if not exists knowledge_generation (singleton boolean primary key check(singleton), generation bigint not null)");
        db.update("insert into knowledge_generation values(true,1) on conflict do nothing");
    }

    public long current() {
        return db.queryForObject("select generation from knowledge_generation where singleton",Long.class);
    }

    public long bump() {
        long revision = db.queryForObject("update knowledge_generation set generation=generation+1 where singleton returning generation", Long.class);
        local.clear();
        return revision;
    }

    private FaqAliases aliases = new FaqAliases("");

    @Value("${rerag.answer-cache.public-faq:}")
    void faq(String rules) { aliases = new FaqAliases(rules); }

    private String id(CacheKey key) {
        try {
            var normalized = new CacheKey(aliases.identity(key),key.grantedSpaces(),new TreeMap<>(key.dimensions()),
                    key.asOf(),key.knowledgeEpoch(),key.pipelineVersion(),key.conversationId(),key.contextFingerprint());
            var digest = MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(normalized).getBytes(StandardCharsets.UTF_8));
            return namespace + key.knowledgeEpoch() + ":{" + HexFormat.of().formatHex(digest) + "}";
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Conversation appends retain their existing version check and idempotency protocol. */
    public Optional<CachedAnswer> get(CacheKey key) {
        String id = id(key);
        var value = local.get(id);
        if (value != null) return validated(key, value, "local_hit");
        long started = System.nanoTime();
        String reply = read(id, "");
        if (reply == null || "MISS".equals(reply)) return Optional.empty();
        return promote(key, id, reply, started);
    }

    AnswerLookup lookup(CacheKey key) {
        String id = id(key);
        long started = System.nanoTime();
        while (true) {
            var value = local.get(id);
            if (value != null) return hitOrBypass(validated(key, value, "local_hit"));
            var latch = new CountDownLatch(1);
            var leader = flights.putIfAbsent(id, latch);
            if (leader != null) {
                event("join_local");
                while (leader.getCount() > 0) await(leader, started);
                continue;
            }
            try {
                var lookup = claim(key, id, started);
                return new AnswerLookup(lookup.hit(), lookup.publish(), () -> {
                    try { lookup.close(); }
                    finally { complete(id, latch); }
                });
            } catch (RuntimeException | Error failure) {
                complete(id, latch);
                throw failure;
            }
        }
    }

    private void complete(String id, CountDownLatch latch) {
        flights.remove(id, latch);
        latch.countDown();
    }

    private AnswerLookup claim(CacheKey key, String id, long started) {
        String owner = UUID.randomUUID().toString();
        boolean joined = false;
        while (true) {
            long beforeRead = System.nanoTime();
            String reply = read(id, owner);
            if (reply == null) {
                // Keep one computation per JVM on a Redis outage. Never publish an unfenced
                // write to Redis after a timeout with unknown ownership.
                return new AnswerLookup(Optional.empty(), (answer, ttl) -> {
                    if (current() == key.knowledgeEpoch()) local.put(id, answer, System.nanoTime(), ttl.toMillis());
                }, () -> {});
            }
            if ("OWNER".equals(reply)) {
                event("owner");
                return new AnswerLookup(Optional.empty(),
                        (answer, ttl) -> publish(key, id, owner, answer, ttl), () -> release(id, owner));
            }
            if (!"WAIT".equals(reply)) return hitOrBypass(promote(key, id, reply, beforeRead));
            if (!joined) event("join_peer");
            joined = true;
            await(null, started);
        }
    }

    private static AnswerLookup hitOrBypass(Optional<CachedAnswer> value) {
        return value.map(AnswerLookup::hit).orElseGet(() ->
                new AnswerLookup(Optional.empty(), (answer, ttl) -> {}, () -> {}));
    }

    private void await(CountDownLatch leader, long started) {
        var turn = LiveTurn.current();
        if (turn != null) turn.check();
        long remaining = maxWaitNanos - (System.nanoTime() - started);
        if (remaining <= 0) {
            event("join_timeout");
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Hot answer still running");
        }
        long pause = Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(ThreadLocalRandom.current().nextLong(100, 201)));
        try {
            if (leader == null) TimeUnit.NANOSECONDS.sleep(pause);
            else leader.await(pause, TimeUnit.NANOSECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Cache wait interrupted");
        }
    }

    private String read(String id, String owner) {
        try {
            return redis.execute(LOOKUP, List.of(id, id + ":lease"), owner);
        } catch (RuntimeException unavailable) {
            failure();
            return null;
        }
    }

    private Optional<CachedAnswer> promote(CacheKey key, String id, String reply, long started) {
        CachedAnswer value;
        long ttl;
        try {
            int split = reply.indexOf(':');
            ttl = Long.parseLong(reply.substring(0, split));
            value = json.readValue(reply.substring(split + 1), CachedAnswer.class);
            if (value == null || ttl <= 0) return Optional.empty();
        } catch (RuntimeException invalid) {
            failure();
            return Optional.empty();
        }
        var checked = validated(key, value, "redis_hit");
        if (checked.isPresent()) local.put(id, value, started, ttl);
        return checked;
    }

    private Optional<CachedAnswer> validated(CacheKey key, CachedAnswer value, String source) {
        if (current() != key.knowledgeEpoch()) return Optional.empty();
        hits.increment();
        event(source);
        return Optional.of(value);
    }

    public void put(CacheKey key, CachedAnswer answer, Duration ttl) {
        publish(key, id(key), "", answer, ttl);
    }

    private void publish(CacheKey key, String id, String owner, CachedAnswer answer, Duration ttl) {
        if (ttl.toMillis() < 1 || current() != key.knowledgeEpoch()) return;
        long started = System.nanoTime();
        long millis = ttl.toMillis();
        try {
            Long written = redis.execute(PUBLISH, List.of(id, id + ":lease"), owner,
                    json.writeValueAsString(answer), Long.toString(millis));
            if (!Long.valueOf(1).equals(written)) {
                event("lease_lost");
                return;
            }
            local.put(id, answer, started, millis);
            String index = namespace + key.knowledgeEpoch() + ":live";
            redis.opsForZSet().add(index, id, System.currentTimeMillis() + millis);
            redis.expire(index, ttl);
        } catch (RuntimeException unavailable) {
            failure();
        }
    }

    private void release(String id, String owner) {
        try {
            redis.execute(RELEASE, List.of(id + ":lease"), owner);
        } catch (RuntimeException unavailable) {
            failure(); // Redis expires an abandoned lease even when the application exits.
        }
    }

    private void event(String name) {
        if (registry == null) return;
        try {
            registry.counter("rerag.hot.cache", "event", name).increment();
        } catch (RuntimeException ignored) { /* Metrics cannot own the request. */ }
    }

    private void failure() {
        errors.increment();
        event("redis_error");
    }

    public void invalidateAll() { bump(); }
    public long failures() { return errors.sum(); }
    public long hits() { return hits.sum(); }
    public int size() {
        String zset = namespace + current() + ":live";
        try {
            redis.opsForZSet().removeRangeByScore(zset,0,System.currentTimeMillis());
            return Math.toIntExact(redis.opsForZSet().size(zset));
        } catch (RuntimeException unavailable) {
            failure();
            return 0;
        }
    }
}
