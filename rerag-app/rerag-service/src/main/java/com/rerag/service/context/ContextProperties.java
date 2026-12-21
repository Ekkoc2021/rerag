package com.rerag.service.context;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * Conversation context configuration under {@code rerag.context.*}. All fields have defaults so
 * the application works without any context properties configured. Values are validated at
 * startup to avoid silently disabling budgets or using an unsupported mode.
 */
@ConfigurationProperties(prefix = "rerag.context")
public record ContextProperties(
        Boolean enabled,
        String mode,
        Integer recentWindowMessages,
        Integer recentWindowTokens,
        Integer summaryTriggerTokens,
        Integer summaryMaxTokens,
        Integer totalMaxTokens,
        Boolean recallEnabled,
        Integer recallTopK,
        Integer recallMaxTokens,
        Boolean rewriteEnabled,
        Boolean cacheDegradedResults,
        External external,
        Boolean exposeRewrittenQuestion,
        String compressor,
        String retriever) {

    public static final String MODE_LOCAL = "local";
    public static final String MODE_EXTERNAL = "external";
    public static final String MODE_HYBRID = "hybrid";
    public static final String COMPRESSOR_LOCAL = "local";
    public static final String COMPRESSOR_REMOTE = "remote";
    public static final String COMPRESSOR_AUTO = "auto";
    public static final String RETRIEVER_LOCAL = "local";
    public static final String RETRIEVER_THIRD_PARTY = "third-party";
    public static final String RETRIEVER_AUTO = "auto";

    @ConstructorBinding
    public ContextProperties {
        enabled = enabled == null || enabled;
        mode = normalizeMode(mode);
        recentWindowMessages = requireAtLeast(recentWindowMessages, 6, 1, "recent-window-messages");
        recentWindowTokens = requireAtLeast(recentWindowTokens, 1200, 1, "recent-window-tokens");
        summaryTriggerTokens = requireAtLeast(summaryTriggerTokens, 1500, 1,
                "summary-trigger-tokens");
        summaryMaxTokens = requireAtLeast(summaryMaxTokens, 400, 1, "summary-max-tokens");
        totalMaxTokens = requireAtLeast(totalMaxTokens, 2000, 1, "total-max-tokens");
        if (recentWindowTokens > totalMaxTokens) {
            throw new IllegalArgumentException(
                    "rerag.context.recent-window-tokens must not exceed"
                            + " rerag.context.total-max-tokens");
        }
        if (summaryMaxTokens > totalMaxTokens) {
            throw new IllegalArgumentException(
                    "rerag.context.summary-max-tokens must not exceed"
                            + " rerag.context.total-max-tokens");
        }
        recallEnabled = recallEnabled == null || recallEnabled;
        recallTopK = requireAtLeast(recallTopK, 3, 1, "recall-top-k");
        recallMaxTokens = requireAtLeast(recallMaxTokens, 300, 1, "recall-max-tokens");
        if (recallMaxTokens > totalMaxTokens) {
            throw new IllegalArgumentException(
                    "rerag.context.recall-max-tokens must not exceed"
                            + " rerag.context.total-max-tokens");
        }
        rewriteEnabled = rewriteEnabled == null || rewriteEnabled;
        cacheDegradedResults = cacheDegradedResults != null && cacheDegradedResults;
        external = external == null ? new External(null, null, null, null) : external;
        exposeRewrittenQuestion = exposeRewrittenQuestion == null || exposeRewrittenQuestion;
        compressor = normalizeChoice(compressor, COMPRESSOR_LOCAL, "compressor",
                COMPRESSOR_LOCAL, COMPRESSOR_REMOTE, COMPRESSOR_AUTO);
        retriever = normalizeChoice(retriever, RETRIEVER_AUTO, "retriever",
                RETRIEVER_LOCAL, RETRIEVER_THIRD_PARTY, RETRIEVER_AUTO);
        // Defaults are applied field by field in the canonical constructor.
    }

    /** Backwards-compatible constructor before compressor/retriever were added. */
    public ContextProperties(Boolean enabled, String mode, Integer recentWindowMessages,
                             Integer recentWindowTokens, Integer summaryTriggerTokens,
                             Integer summaryMaxTokens, Integer totalMaxTokens,
                             Boolean recallEnabled, Integer recallTopK, Integer recallMaxTokens,
                             Boolean rewriteEnabled, Boolean cacheDegradedResults,
                             External external, Boolean exposeRewrittenQuestion) {
        this(enabled, mode, recentWindowMessages, recentWindowTokens, summaryTriggerTokens,
                summaryMaxTokens, totalMaxTokens, recallEnabled, recallTopK, recallMaxTokens,
                rewriteEnabled, cacheDegradedResults, external, exposeRewrittenQuestion,
                null, null);
    }

    /** Backwards-compatible constructor before exposeRewrittenQuestion was added. */
    public ContextProperties(Boolean enabled, String mode, Integer recentWindowMessages,
                             Integer recentWindowTokens, Integer summaryTriggerTokens,
                             Integer summaryMaxTokens, Integer totalMaxTokens,
                             Boolean recallEnabled, Integer recallTopK, Integer recallMaxTokens,
                             Boolean rewriteEnabled, Boolean cacheDegradedResults,
                             External external) {
        this(enabled, mode, recentWindowMessages, recentWindowTokens, summaryTriggerTokens,
                summaryMaxTokens, totalMaxTokens, recallEnabled, recallTopK, recallMaxTokens,
                rewriteEnabled, cacheDegradedResults, external, null, null, null);
    }

    /** All defaults with no configured overrides. */
    public static ContextProperties defaults() {
        return new ContextProperties(null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }

    private static String normalizeChoice(String raw, String defaultValue, String name,
                                          String... allowed) {
        String value = raw == null || raw.isBlank()
                ? defaultValue : raw.strip().toLowerCase(Locale.ROOT);
        for (String candidate : allowed) {
            if (candidate.equals(value)) {
                return value;
            }
        }
        throw new IllegalArgumentException("rerag.context." + name + " must be one of "
                + String.join(", ", allowed) + ": " + raw);
    }

    private static String normalizeMode(String raw) {
        String mode = raw == null || raw.isBlank()
                ? MODE_LOCAL : raw.strip().toLowerCase(Locale.ROOT);
        if (!mode.equals(MODE_LOCAL) && !mode.equals(MODE_EXTERNAL) && !mode.equals(MODE_HYBRID)) {
            throw new IllegalArgumentException(
                    "rerag.context.mode must be one of local, external, hybrid: " + raw);
        }
        return mode;
    }

    private static int requireAtLeast(Integer value, int defaultValue, int minimum, String name) {
        int resolved = value == null ? defaultValue : value;
        if (resolved < minimum) {
            throw new IllegalArgumentException("rerag.context." + name + " must be at least "
                    + minimum);
        }
        return resolved;
    }

    /**
     * External context/memory/compression HTTP endpoint settings. Used when
     * {@code rerag.context.mode} is {@code external} or {@code hybrid}, or when
     * {@code rerag.context.retriever=third-party} / {@code rerag.context.compressor=remote|auto}
     * explicitly select a third-party adapter. {@code baseUrl} is validated when the shared
     * {@link ExternalContextHttpClient} is constructed.
     */
    public record External(String baseUrl, String apiKey, Duration connectTimeout,
                           Duration requestTimeout) {

        public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);
        public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(5);

        public External {
            baseUrl = baseUrl == null ? "" : baseUrl.strip();
            apiKey = apiKey == null ? "" : apiKey;
            connectTimeout = positive(connectTimeout, DEFAULT_CONNECT_TIMEOUT, "connect-timeout");
            requestTimeout = positive(requestTimeout, DEFAULT_REQUEST_TIMEOUT, "request-timeout");
        }

        private static Duration positive(Duration value, Duration defaultValue, String name) {
            Duration resolved = Objects.requireNonNullElse(value, defaultValue);
            if (resolved.isZero() || resolved.isNegative()) {
                throw new IllegalArgumentException(
                        "rerag.context.external." + name + " must be positive");
            }
            return resolved;
        }

        /** Redacted representation: the API key never appears in logs or error messages. */
        @Override
        public String toString() {
            return "External[baseUrl=" + baseUrl
                    + ", apiKey=" + (apiKey.isEmpty() ? "" : "***")
                    + ", connectTimeout=" + connectTimeout
                    + ", requestTimeout=" + requestTimeout + ']';
        }
    }
}
