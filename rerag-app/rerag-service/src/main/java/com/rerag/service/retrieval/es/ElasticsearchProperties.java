package com.rerag.service.retrieval.es;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Connection settings for the Elasticsearch evidence adapter. Credentials are supplied only from
 * external configuration (never embedded here): either an API key or a username/password pair.
 * The index defaults to {@value #DEFAULT_INDEX}.
 */
@ConfigurationProperties(prefix = "rerag.elasticsearch")
public record ElasticsearchProperties(String url, String index, String username, String password,
                                      String apiKey, Duration connectTimeout,
                                      Duration requestTimeout) {

    public static final String DEFAULT_INDEX = "rerag-evidence";
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final Pattern INDEX_NAME_PATTERN = Pattern.compile("[a-z0-9._-]+");
    private static final int MAX_INDEX_NAME_BYTES = 255;

    public ElasticsearchProperties {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("rerag.elasticsearch.url must not be blank");
        }
        url = url.strip();
        index = index == null ? DEFAULT_INDEX : index;
        if (!isValidIndexName(index)) {
            throw new IllegalArgumentException(
                    "rerag.elasticsearch.index is not a valid Elasticsearch index name");
        }
        apiKey = optionalText(apiKey, "rerag.elasticsearch.api-key");
        username = optionalText(username, "rerag.elasticsearch.username");
        password = optionalText(password, "rerag.elasticsearch.password");
        if (apiKey != null && (username != null || password != null)) {
            throw new IllegalArgumentException("Configure either rerag.elasticsearch.api-key or"
                    + " rerag.elasticsearch.username/password, not both");
        }
        if ((username == null) != (password == null)) {
            throw new IllegalArgumentException("rerag.elasticsearch.username and"
                    + " rerag.elasticsearch.password must be set together");
        }
        connectTimeout = positiveOrDefault(connectTimeout, DEFAULT_CONNECT_TIMEOUT,
                "rerag.elasticsearch.connect-timeout");
        requestTimeout = positiveOrDefault(requestTimeout, DEFAULT_REQUEST_TIMEOUT,
                "rerag.elasticsearch.request-timeout");
    }

    @Override
    public String toString() {
        return "ElasticsearchProperties[url=" + url
                + ", index=" + index
                + ", username=" + username
                + ", password=" + redacted(password)
                + ", apiKey=" + redacted(apiKey)
                + ", connectTimeout=" + connectTimeout
                + ", requestTimeout=" + requestTimeout + "]";
    }

    private static String optionalText(String value, String name) {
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

    private static boolean isValidIndexName(String name) {
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return false;
        }
        if (name.getBytes(StandardCharsets.UTF_8).length > MAX_INDEX_NAME_BYTES) {
            return false;
        }
        if (!INDEX_NAME_PATTERN.matcher(name).matches()) {
            return false;
        }
        char first = name.charAt(0);
        return first != '-' && first != '_' && first != '+';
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
