package com.rerag.service.context;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;

/**
 * Minimal HTTP transport shared by the external context provider, third-party retriever and
 * remote compressor (JDK {@link HttpClient} + Jackson). The optional API key is sent in the
 * {@code api-key} header and never appears in URLs, exception messages or {@link #toString()}.
 * Construction performs validation only; no network call happens until {@link #post} is invoked.
 */
public final class ExternalContextHttpClient {

    static final int MAX_RESPONSE_CHARS = 262_144;
    private static final String JSON = "application/json";
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final String baseUrl;
    private final String apiKey;
    private final Duration requestTimeout;
    private final HttpClient httpClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public ExternalContextHttpClient(ContextProperties.External external) {
        this(external.baseUrl(), external.apiKey(), external.connectTimeout(),
                external.requestTimeout());
    }

    public ExternalContextHttpClient(String baseUrl, String apiKey, Duration connectTimeout,
                                     Duration requestTimeout) {
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.apiKey = validateApiKey(apiKey);
        Duration connect = positiveOrDefault(connectTimeout, DEFAULT_CONNECT_TIMEOUT,
                "connect-timeout");
        this.requestTimeout = positiveOrDefault(requestTimeout, DEFAULT_REQUEST_TIMEOUT,
                "request-timeout");
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(connect)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    ObjectMapper mapper() {
        return mapper;
    }

    /** Sends one JSON POST and returns the decoded JSON body; failures are typed. */
    public JsonNode post(String path, ObjectNode body) {
        Objects.requireNonNull(body, "body");
        String suffix = path == null ? "" : path;
        if (suffix.isEmpty() || suffix.charAt(0) != '/') {
            throw new IllegalArgumentException("request path must start with '/'");
        }
        String encoded;
        try {
            encoded = mapper.writeValueAsString(body);
        } catch (JsonProcessingException failure) {
            throw new ExternalContextException("External context request could not be encoded",
                    null, false, null);
        }
        HttpRequest.Builder builder;
        try {
            builder = HttpRequest.newBuilder(URI.create(baseUrl + suffix))
                    .timeout(requestTimeout)
                    .header("Accept", JSON)
                    .header("Content-Type", JSON)
                    .POST(HttpRequest.BodyPublishers.ofString(encoded, StandardCharsets.UTF_8));
            if (!apiKey.isEmpty()) {
                builder.header("api-key", apiKey);
            }
        } catch (IllegalArgumentException failure) {
            throw new ExternalContextException("External context request is invalid", null, false,
                    null);
        }
        HttpResponse<InputStream> response;
        try {
            response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException failure) {
            throw new ExternalContextException("External context request timed out", null, true,
                    failure);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new ExternalContextException("External context request was interrupted", null,
                    true, failure);
        } catch (IOException failure) {
            throw new ExternalContextException("External context service is unavailable", null,
                    true, failure);
        }
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            closeQuietly(response.body());
            throw new ExternalContextException("External context service returned HTTP " + status,
                    status, retryable(status), null);
        }
        String responseBody;
        try (InputStream responseStream = response.body()) {
            if (responseStream == null) {
                throw ExternalContextException.invalidResponse(
                        "External context response was empty or too large");
            }
            responseBody = readBounded(responseStream);
        } catch (IOException failure) {
            throw new ExternalContextException("External context service is unavailable", null,
                    true, failure);
        }
        if (responseBody.isBlank()) {
            throw ExternalContextException.invalidResponse(
                    "External context response was empty or too large");
        }
        try {
            JsonNode root = mapper.readTree(responseBody);
            if (root == null) {
                throw ExternalContextException.invalidResponse(
                        "External context response could not be decoded");
            }
            return root;
        } catch (JsonProcessingException failure) {
            // Intentionally omit parser detail so response content cannot leak into messages.
            throw ExternalContextException.invalidResponse(
                    "External context response could not be decoded");
        }
    }

    /** Redacted representation: the API key is never shown. */
    @Override
    public String toString() {
        return "ExternalContextHttpClient[baseUrl=" + baseUrl
                + ", apiKey=" + (apiKey.isEmpty() ? "" : "***")
                + ", requestTimeout=" + requestTimeout + ']';
    }

    private static boolean retryable(int status) {
        return status == 429 || (status >= 500 && status < 600);
    }

    /**
     * Reads at most {@link #MAX_RESPONSE_CHARS} characters from the body stream and fails as soon
     * as one more character arrives, so an oversized response is never buffered in full.
     */
    private static String readBounded(InputStream body) throws IOException {
        StringBuilder content = new StringBuilder();
        char[] buffer = new char[8_192];
        try (Reader reader = new InputStreamReader(body, StandardCharsets.UTF_8)) {
            int read;
            while ((read = reader.read(buffer)) != -1) {
                int allowed = MAX_RESPONSE_CHARS + 1 - content.length();
                if (allowed <= 0 || read >= allowed) {
                    throw ExternalContextException.invalidResponse(
                            "External context response was empty or too large");
                }
                content.append(buffer, 0, read);
            }
        }
        return content.toString();
    }

    private static void closeQuietly(InputStream body) {
        if (body == null) {
            return;
        }
        try {
            body.close();
        } catch (IOException ignored) {
            // Best-effort cleanup of an unused error response body.
        }
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "rerag.context.external.base-url must not be blank");
        }
        String normalized = raw.strip().replaceAll("/+$", "");
        URI uri;
        try {
            uri = URI.create(normalized);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException(
                    "rerag.context.external.base-url is not a valid URL");
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http")
                && !scheme.equalsIgnoreCase("https"))
                || uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException(
                    "rerag.context.external.base-url must be an http or https URL");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException(
                    "rerag.context.external.base-url must not contain credentials");
        }
        if ((uri.getRawQuery() != null && !uri.getRawQuery().isEmpty())
                || (uri.getRawFragment() != null && !uri.getRawFragment().isEmpty())) {
            throw new IllegalArgumentException(
                    "rerag.context.external.base-url must not contain a query or fragment");
        }
        // The credential-free / http(s) checks above also keep secrets out of URLs.
        return normalized;
    }

    private static String validateApiKey(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        if (ContextSanitizer.hasControlCharacter(raw)) {
            throw new IllegalArgumentException(
                    "rerag.context.external.api-key contains invalid characters");
        }
        return raw;
    }

    private static Duration positiveOrDefault(Duration value, Duration fallback, String name) {
        Duration resolved = value == null ? fallback : value;
        if (resolved.isZero() || resolved.isNegative()) {
            throw new IllegalArgumentException(
                    "rerag.context.external." + name + " must be positive");
        }
        return resolved;
    }
}
