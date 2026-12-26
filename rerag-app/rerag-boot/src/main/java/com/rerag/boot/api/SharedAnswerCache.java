package com.rerag.boot.api;

import com.rerag.service.cache.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Keep the generation in durable storage so a Redis restart can only cost a miss. */
@Component
@Primary
@ConditionalOnProperty(name="rerag.shared-cache",havingValue="true")
public final class SharedAnswerCache implements AnswerCache, KnowledgeEpoch {
    private final StringRedisTemplate redis;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final String namespace;
    private final LongAdder errors = new LongAdder();
    private final LongAdder hits = new LongAdder();

    public SharedAnswerCache(StringRedisTemplate redis, JdbcTemplate db, ObjectMapper json,
                             @Value("${rerag.deployment}") String deployment) {
        if (!deployment.matches("[a-z0-9-]{1,40}")) throw new IllegalArgumentException("Deployment name");
        this.namespace = "rerag:" + deployment + ":";
        this.db = db;
        this.redis = redis;
        this.json = json;
        db.execute("create table if not exists knowledge_generation (singleton boolean primary key check(singleton), generation bigint not null)");
        db.update("insert into knowledge_generation values(true,1) on conflict do nothing");
    }

    public long current() {
        return db.queryForObject("select generation from knowledge_generation where singleton",Long.class);
    }

    public long bump() {
        return db.queryForObject("update knowledge_generation set generation=generation+1 where singleton returning generation", Long.class);
    }

    private String digest(CacheKey key) {
        try {
            var normalized = new CacheKey(key.question(),key.grantedSpaces(),new TreeMap<>(key.dimensions()),
                    key.asOf(),key.knowledgeEpoch(),key.pipelineVersion(),key.conversationId(),key.contextFingerprint());
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(normalized).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public Optional<CachedAnswer> get(CacheKey key) {
        String text;
        try {
            text = redis.opsForValue().get(namespace + key.knowledgeEpoch() + ":" + digest(key));
        } catch (RuntimeException unavailable) {
            errors.increment();
            return Optional.empty();
        }
        if (text == null || current() != key.knowledgeEpoch()) return Optional.empty();
        try {
            var result = json.readValue(text,CachedAnswer.class);
            hits.increment();
            return Optional.of(result);
        } catch (RuntimeException invalid) {
            errors.increment();
            return Optional.empty();
        }
    }

    public void put(CacheKey key, CachedAnswer answer, Duration ttl) {
        if (ttl.isNegative() || ttl.isZero() || current()!=key.knowledgeEpoch()) return;
        try {
            String prefix = namespace + key.knowledgeEpoch() + ":";
            String id = digest(key);
            redis.opsForValue().set(prefix + id,json.writeValueAsString(answer),ttl);
            redis.opsForZSet().add(prefix + "live",id,System.currentTimeMillis() + ttl.toMillis());
            redis.expire(prefix + "live",ttl);
        } catch (RuntimeException unavailable) {
            errors.increment();
        }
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
            errors.increment();
            return 0;
        }
    }
}
