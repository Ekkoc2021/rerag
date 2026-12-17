package com.rerag.service.wiki;

import com.rerag.service.retrieval.TrustLevel;
import java.net.URI;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the configurable Wiki/online-docs connector
 * ({@code rerag.wiki.*}). Every value is validated while binding so a bad configuration fails at
 * startup instead of during a sync. {@link WikiConfig} optionally activates this properties bean
 * and the default source/sync beans when {@code rerag.wiki.base-url} is configured.
 *
 * <p>The token is external configuration only — no default secret is embedded here. The record's
 * {@link #toString()} redacts it, and transport errors never include it. {@code tokenHeader}
 * defaults to {@code Authorization} with the {@code "Bearer "} prefix; set a blank
 * {@code token-prefix} to send the raw token in a custom header.
 *
 * <p>{@code listPath} is a path-and-query template relative to {@code base-url}. It must start
 * with {@code /} and contain {@code {since}}; the default is
 * {@code /api/pages?updatedSince={since}&includeDeleted=true}. An explicit
 * {@code {includeDeleted}} placeholder is also supported. The {@code since} value is URL-encoded
 * (ISO-8601 instant text). For templates that spell the flag literally, the literal
 * {@code includeDeleted=true} is flipped to {@code includeDeleted=false} when false is requested,
 * and the literal {@code includeDeleted=false} is flipped to {@code includeDeleted=true} when true
 * is requested.
 *
 * <p>{@code knowledgeSpace}, {@code region} and {@code channel} are required source defaults;
 * {@code productCode} is optional because individual pages may provide it, though ingestion
 * currently rejects any live page without a product code. {@code documentIdPrefix} defaults to
 * {@code wiki}; a page becomes {@code <prefix>-<pageId>}. {@code failOnPageError} defaults to
 * {@code false} (collect per-page errors and continue); when true the first failing page aborts
 * the batch while preserving earlier committed page progress.
 */
@ConfigurationProperties(prefix = "rerag.wiki")
public record WikiProperties(String baseUrl, String token, String tokenHeader,
                             String tokenPrefix, String listPath, String knowledgeSpace,
                             String productCode, String region, String channel,
                             TrustLevel trustLevelDefault, String documentIdPrefix,
                             Duration connectTimeout, Duration readTimeout,
                             boolean failOnPageError) {

    public static final String DEFAULT_LIST_PATH =
            "/api/pages?updatedSince={since}&includeDeleted=true";
    public static final String DEFAULT_TOKEN_HEADER = "Authorization";
    public static final String DEFAULT_TOKEN_PREFIX = "Bearer ";
    public static final String DEFAULT_DOCUMENT_ID_PREFIX = "wiki";
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(30);

    private static final Pattern RESOURCE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern HEADER_NAME =
            Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");

    public WikiProperties {
        baseUrl = requireBaseUrl(baseUrl);
        token = requireHeaderText(token, "rerag.wiki.token");
        tokenHeader = tokenHeader == null
                ? DEFAULT_TOKEN_HEADER : requireHeaderName(tokenHeader);
        tokenPrefix = tokenPrefix == null
                ? DEFAULT_TOKEN_PREFIX : requireNoControl(tokenPrefix, "tokenPrefix");
        listPath = listPath == null ? DEFAULT_LIST_PATH : requireListPath(listPath);
        knowledgeSpace = requireResourceId(knowledgeSpace, "knowledgeSpace");
        productCode = optionalText(productCode, "productCode");
        region = requireText(region, "region").strip();
        channel = requireText(channel, "channel").strip();
        trustLevelDefault = trustLevelDefault == null ? TrustLevel.OFFICIAL : trustLevelDefault;
        documentIdPrefix = documentIdPrefix == null
                ? DEFAULT_DOCUMENT_ID_PREFIX : requireResourceId(documentIdPrefix, "documentIdPrefix");
        connectTimeout = timeoutOrDefault(connectTimeout, DEFAULT_CONNECT_TIMEOUT,
                "connectTimeout");
        readTimeout = timeoutOrDefault(readTimeout, DEFAULT_READ_TIMEOUT, "readTimeout");
    }

    /** Redacted representation: the raw token never appears in logs or diagnostics. */
    @Override
    public String toString() {
        return "WikiProperties[baseUrl=" + baseUrl
                + ", token=***"
                + ", tokenHeader=" + tokenHeader
                + ", tokenPrefix=" + tokenPrefix
                + ", listPath=" + listPath
                + ", knowledgeSpace=" + knowledgeSpace
                + ", productCode=" + productCode
                + ", region=" + region
                + ", channel=" + channel
                + ", trustLevelDefault=" + trustLevelDefault
                + ", documentIdPrefix=" + documentIdPrefix
                + ", connectTimeout=" + connectTimeout
                + ", readTimeout=" + readTimeout
                + ", failOnPageError=" + failOnPageError + ']';
    }

    private static String requireBaseUrl(String value) {
        String stripped = requireText(value, "rerag.wiki.base-url").strip();
        URI uri;
        try {
            uri = URI.create(stripped);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException(
                    "rerag.wiki.base-url must be an absolute HTTP(S) URL", failure);
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException(
                    "rerag.wiki.base-url must use http or https");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException(
                    "rerag.wiki.base-url must include a host");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException(
                    "rerag.wiki.base-url must not contain user credentials");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException(
                    "rerag.wiki.base-url must not contain a query or fragment");
        }
        return stripped;
    }

    private static String requireHeaderText(String value, String name) {
        String stripped = requireText(value, name).strip();
        return requireNoControl(stripped, name);
    }

    private static String requireHeaderName(String value) {
        String stripped = requireText(value, "tokenHeader").strip();
        requireNoControl(stripped, "tokenHeader");
        if (!HEADER_NAME.matcher(stripped).matches()) {
            throw new IllegalArgumentException("tokenHeader is not a valid HTTP header name");
        }
        return stripped;
    }

    private static String requireListPath(String value) {
        String stripped = requireText(value, "listPath").strip();
        requireNoControl(stripped, "listPath");
        if (!stripped.startsWith("/")) {
            throw new IllegalArgumentException("listPath must start with '/'");
        }
        boolean hasSince = false;
        int index = 0;
        while (index < stripped.length()) {
            char current = stripped.charAt(index);
            if (Character.isWhitespace(current)) {
                throw new IllegalArgumentException("listPath must not contain whitespace");
            }
            if (current == '{') {
                int close = stripped.indexOf('}', index + 1);
                if (close < 0) {
                    throw new IllegalArgumentException("listPath has an unclosed placeholder");
                }
                String name = stripped.substring(index + 1, close);
                if ("since".equals(name)) {
                    hasSince = true;
                } else if (!"includeDeleted".equals(name)) {
                    throw new IllegalArgumentException(
                            "listPath has an unsupported placeholder: {" + name + "}");
                }
                index = close + 1;
            } else if (current == '}') {
                throw new IllegalArgumentException("listPath has an unmatched closing brace");
            } else {
                index++;
            }
        }
        if (!hasSince) {
            throw new IllegalArgumentException("listPath must contain the {since} placeholder");
        }
        return stripped;
    }

    private static String requireResourceId(String value, String name) {
        String stripped = requireText(value, name).strip();
        requireNoControl(stripped, name);
        if (!RESOURCE_ID.matcher(stripped).matches()) {
            throw new IllegalArgumentException(
                    name + " must match [A-Za-z0-9_-]{1,64}: " + value);
        }
        return stripped;
    }

    private static String optionalText(String value, String name) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return requireText(value, name).strip();
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return requireNoControl(value, name);
    }

    private static String requireNoControl(String value, String name) {
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (current < 0x20 || current == 0x7f) {
                throw new IllegalArgumentException(name + " must not contain control characters");
            }
        }
        return value;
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
