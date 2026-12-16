package com.rerag.service.config;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the verified-answer cache. Defaults keep the development path working with no
 * properties file: a one-hour TTL and a fixed pipeline version.
 *
 * <p>{@code pipelineVersion} must change whenever prompts, the model, or the reasoning policy
 * change in a way that can alter answers. It is part of the cache key. A multi-instance deployment
 * (for example Redis) must use the same pipeline version everywhere; a per-instance value would
 * partition or stale the shared cache.
 */
@ConfigurationProperties(prefix = "rerag.answer-cache")
public record AnswerCacheProperties(Duration ttl, String pipelineVersion) {

    public static final Duration DEFAULT_TTL = Duration.ofHours(1);
    public static final String DEFAULT_PIPELINE_VERSION = "rerag-reasoning-v1";

    public AnswerCacheProperties {
        ttl = ttl == null ? DEFAULT_TTL : ttl;
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("rerag.answer-cache.ttl must be positive");
        }
        pipelineVersion = pipelineVersion == null || pipelineVersion.isBlank()
                ? DEFAULT_PIPELINE_VERSION : pipelineVersion.strip();
        Objects.requireNonNull(pipelineVersion, "pipelineVersion");
    }
}
