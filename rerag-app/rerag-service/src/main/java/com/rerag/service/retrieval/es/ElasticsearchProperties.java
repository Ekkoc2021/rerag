package com.rerag.service.retrieval.es;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * Connection and retrieval settings for the Elasticsearch evidence adapter. Credentials are
 * supplied only from external configuration (never embedded here): either an API key or a
 * username/password pair. The index defaults to {@value #DEFAULT_INDEX}.
 *
 * <p>Hybrid retrieval is opt-in via {@code rerag.elasticsearch.hybrid-enabled}. When disabled the
 * adapter keeps the original exact-filter, chunkId-ordered behavior and never writes vectors.
 * Enabling hybrid retrieval on an existing index, or changing
 * {@code rerag.elasticsearch.embedding-dimensions}, requires recreating that index: the adapter
 * validates an existing hybrid mapping and fails with a typed error asking for a rebuild when the
 * vector field is missing or incompatible.
 */
@ConfigurationProperties(prefix = "rerag.elasticsearch")
public record ElasticsearchProperties(String url, String index, String username, String password,
                                      String apiKey, Duration connectTimeout,
                                      Duration requestTimeout, boolean hybridEnabled,
                                      Integer embeddingDimensions, Integer candidateLimit,
                                      Integer numCandidates, Integer rrfK,
                                      Integer rerankLimit) {

    public static final String DEFAULT_INDEX = "rerag-evidence";
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);
    public static final int DEFAULT_EMBEDDING_DIMENSIONS = 1024;
    public static final int DEFAULT_CANDIDATE_LIMIT = 50;
    public static final int DEFAULT_NUM_CANDIDATES = 100;
    public static final int DEFAULT_RRF_K = 60;
    private static final Pattern INDEX_NAME_PATTERN = Pattern.compile("[a-z0-9._-]+");
    private static final int MAX_INDEX_NAME_BYTES = 255;

    /** Backwards-compatible constructor with hybrid retrieval disabled and default tuning. */
    public ElasticsearchProperties(String url, String index, String username, String password,
                                   String apiKey, Duration connectTimeout,
                                   Duration requestTimeout) {
        this(url, index, username, password, apiKey, connectTimeout, requestTimeout,
                false, null, null, null, null, null);
    }

    @ConstructorBinding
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
        embeddingDimensions = positiveOrDefault(embeddingDimensions,
                DEFAULT_EMBEDDING_DIMENSIONS, "rerag.elasticsearch.embedding-dimensions");
        candidateLimit = positiveOrDefault(candidateLimit, DEFAULT_CANDIDATE_LIMIT,
                "rerag.elasticsearch.candidate-limit");
        numCandidates = positiveOrDefault(numCandidates, DEFAULT_NUM_CANDIDATES,
                "rerag.elasticsearch.num-candidates");
        rrfK = positiveOrDefault(rrfK, DEFAULT_RRF_K, "rerag.elasticsearch.rrf-k");
        if (hybridEnabled && numCandidates < candidateLimit) {
            throw new IllegalArgumentException("rerag.elasticsearch.num-candidates must be"
                    + " greater than or equal to rerag.elasticsearch.candidate-limit");
        }
        if (rerankLimit != null && rerankLimit <= 0) {
            throw new IllegalArgumentException("rerag.elasticsearch.rerank-limit must be positive");
        }
    }

    @Override
    public String toString() {
        return "ElasticsearchProperties[url=" + url
                + ", index=" + index
                + ", username=" + username
                + ", password=" + redacted(password)
                + ", apiKey=" + redacted(apiKey)
                + ", connectTimeout=" + connectTimeout
                + ", requestTimeout=" + requestTimeout
                + ", hybridEnabled=" + hybridEnabled
                + ", embeddingDimensions=" + embeddingDimensions
                + ", candidateLimit=" + candidateLimit
                + ", numCandidates=" + numCandidates
                + ", rrfK=" + rrfK
                + ", rerankLimit=" + rerankLimit + "]";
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

    private static int positiveOrDefault(Integer value, int fallback, String name) {
        if (value == null) {
            return fallback;
        }
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }
}
