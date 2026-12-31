package com.rerag.boot.api;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** Two GCRA buckets, charged together on Redis time. Rejections consume neither. */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.admission.redis", havingValue="true")
final class SharedAdmission {
    private static final DefaultRedisScript<Long> ACQUIRE = new DefaultRedisScript<>("""
        local t = redis.call('TIME')
        local now = tonumber(t[1])*1000 + math.floor(tonumber(t[2])/1000)
        local next = {}
        local wait = 0
        for i=1,2 do
            local interval = math.ceil(60000 / tonumber(ARGV[2*i-1]))
            local capacity = tonumber(ARGV[2*i])
            local previous = tonumber(redis.call('GET', KEYS[i]) or '0')
            next[i] = math.max(previous, now) + interval
            wait = math.max(wait, next[i] - capacity * interval - now)
        end
        if wait > 0 then return math.ceil(wait/1000) end
        for i=1,2 do
            redis.call('SET',KEYS[i],next[i],'PX',next[i]-now)
        end
        return 0
        """, Long.class);

    private final StringRedisTemplate redis;
    private final MeterRegistry meters;
    private final String prefix;
    private final String[] limits;

    SharedAdmission(StringRedisTemplate redis, MeterRegistry meters,
            @Value("${rerag.admission.namespace:${rerag.deployment}}") String deployment,
            @Value("${rerag.admission.user-rpm:120}") int userRate,
            @Value("${rerag.admission.user-burst:24}") int userBurst,
            @Value("${rerag.admission.tenant-rpm:1200}") int tenantRate,
            @Value("${rerag.admission.tenant-burst:120}") int tenantBurst) {
        this.redis = redis;
        this.meters = meters;
        if (!deployment.matches("[a-z0-9-]{1,40}")) throw new IllegalArgumentException("Admission namespace");
        prefix = "rerag:" + deployment + ":admit:";
        limits = java.util.stream.IntStream.of(userRate, userBurst, tenantRate, tenantBurst)
                .mapToObj(SharedAdmission::checked).toArray(String[]::new);
    }

    private static String checked(int value) {
        if (value < 1 || value > 60000) throw new IllegalArgumentException("Admission limit outside 1..60000");
        return Integer.toString(value);
    }

    int retryAfter(String tenant, String actor) {
        String slot = prefix + "{" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(tenant.getBytes(StandardCharsets.UTF_8)) + "}:";
        try {
            Long seconds = redis.execute(ACQUIRE, List.of(slot+"actor:"+actor, slot+"tenant"), (Object[]) limits);
            if (seconds == null) return -1;
            meters.counter("rerag.admission.decisions", "outcome", seconds == 0 ? "admit" : "reject").increment();
            return Math.toIntExact(seconds);
        } catch (org.springframework.dao.DataAccessException unavailable) {
            meters.counter("rerag.admission.decisions", "outcome", "unavailable").increment();
            return -1;
        }
    }
}
