package com.rerag.service.retrieval;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the optional HTTP reranking adapter. The endpoint, model and optional API key are
 * supplied only from external configuration (never embedded here). Timeouts default to
 * {@value #DEFAULT_CONNECT_TIMEOUT_SECONDS}s connect and {@value #DEFAULT_REQUEST_TIMEOUT_SECONDS}s
 * request, matching the single-model-call budget in the design.
 */
@ConfigurationProperties(prefix = "rerag.rerank")
public record RerankProperties(String url, String model, String apiKey, Duration connectTimeout,
                               Duration requestTimeout) {

    public static final long DEFAULT_CONNECT_TIMEOUT_SECONDS = 2;
    public static final long DEFAULT_REQUEST_TIMEOUT_SECONDS = 2;
    public static final Duration DEFAULT_CONNECT_TIMEOUT =
            Duration.ofSeconds(DEFAULT_CONNECT_TIMEOUT_SECONDS);
    public static final Duration DEFAULT_REQUEST_TIMEOUT =
            Duration.ofSeconds(DEFAULT_REQUEST_TIMEOUT_SECONDS);

    public RerankProperties {
        url = requireUrl(url);
        model = requireText(model, "rerag.rerank.model");
        apiKey = optionalSecret(apiKey, "rerag.rerank.api-key");
        connectTimeout = positiveOrDefault(connectTimeout, DEFAULT_CONNECT_TIMEOUT,
                "rerag.rerank.connect-timeout");
        requestTimeout = positiveOrDefault(requestTimeout, DEFAULT_REQUEST_TIMEOUT,
                "rerag.rerank.request-timeout");
    }

    @Override
    public String toString() {
        return "RerankProperties[url=" + url
                + ", model=" + model
                + ", apiKey=" + redacted(apiKey)
                + ", connectTimeout=" + connectTimeout
                + ", requestTimeout=" + requestTimeout + "]";
    }

    private static String requireUrl(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("rerag.rerank.url must not be blank");
        }
        if (containsControlCharacter(value)) {
            throw new IllegalArgumentException("rerag.rerank.url must not contain control characters");
        }
        String normalized = value.strip();
        URI uri;
        try {
            uri = URI.create(normalized);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("rerag.rerank.url is not a valid URI", failure);
        }
        String scheme = uri.getScheme();
        if (uri.getHost() == null || scheme == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException("rerag.rerank.url must be an http(s) URL");
        }
        return normalized;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        if (containsControlCharacter(value)) {
            throw new IllegalArgumentException(name + " must not contain control characters");
        }
        return value;
    }

    private static String optionalSecret(String value, String name) {
        if (value == null) {
            return null;
        }
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        if (containsControlCharacter(value)) {
            throw new IllegalArgumentException(name + " must not contain control characters");
        }
        return value;
    }

    private static boolean containsControlCharacter(String value) {
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character < 0x20 || character == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static String redacted(String value) {
        return value == null ? "null" : "***";
    }

    private static Duration positiveOrDefault(Duration value, Duration fallback, String name) {
        if (value == null) {
            return fallback;
        }
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }
}
