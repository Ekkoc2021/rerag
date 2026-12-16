package com.rerag.service.ingest;

import java.time.Duration;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Parser service endpoint settings. The token comes from external configuration only; no default
 * secret is embedded here.
 */
@ConfigurationProperties(prefix = "rerag.parser")
public record ParserProperties(String baseUrl, String token, Duration connectTimeout,
                               Duration readTimeout) {

    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(30);

    public ParserProperties(String baseUrl, String token) {
        this(baseUrl, token, null, null);
    }

    @ConstructorBinding
    public ParserProperties {
        if (baseUrl != null && baseUrl.isBlank()) {
            throw new IllegalArgumentException("rerag.parser.base-url must not be blank");
        }
        if (token != null && token.isBlank()) {
            throw new IllegalArgumentException("rerag.parser.token must not be blank");
        }
        connectTimeout = timeoutOrDefault(connectTimeout, DEFAULT_CONNECT_TIMEOUT,
                "rerag.parser.connect-timeout");
        readTimeout = timeoutOrDefault(readTimeout, DEFAULT_READ_TIMEOUT,
                "rerag.parser.read-timeout");
    }

    private static Duration timeoutOrDefault(Duration timeout, Duration fallback, String name) {
        if (timeout == null) {
            return fallback;
        }
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return timeout;
    }
}
