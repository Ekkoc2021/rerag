package com.rerag.service.wiki;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rerag.service.retrieval.TrustLevel;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Configurable HTTP adapter for a Wiki/online-docs list endpoint, implemented with the JDK
 * {@link HttpClient} and Jackson.
 *
 * <p>Documented REST contract: {@code GET <base-url><listPath>} where {@code listPath} defaults
 * to {@code /api/pages?updatedSince={since}&includeDeleted=true}. {@code {since}} is replaced by
 * the URL-encoded ISO-8601 text of the requested instant and {@code {includeDeleted}}, when
 * present, by {@code true}/{@code false}. For templates that spell the flag literally, the default
 * {@code includeDeleted=true} literal is flipped symmetrically to {@code includeDeleted=false}
 * when false is requested, and a literal {@code includeDeleted=false} is flipped to
 * {@code includeDeleted=true} when true is requested. The token is sent only in the configured
 * header (never in the URL) and is never echoed in messages or {@link #toString()}.
 *
 * <p>The response must be a JSON array whose entries carry inline page content:
 * <pre>{@code
 * [{
 *   "id": "pricing-a",
 *   "title": "A plan tariff",
 *   "content": "# A plan\n...",
 *   "updatedAt": "2026-01-02T03:04:05Z",
 *   "deleted": false,
 *   "space": "retail",
 *   "dimensions": {"plan": "A", "market": "GE"},
 *   "validFrom": "2026-01-01T00:00:00Z",
 *   "validUntil": "2027-01-01T00:00:00Z",
 *   "trustLevel": "OFFICIAL"
 * }]
 * }</pre>
 * {@code id} and {@code updatedAt} are required; a delete marker only needs those plus
 * {@code deleted: true}. Content is carried inline so one list call is enough per sync. Duplicate
 * page IDs in one response (after trimming/normalization) are rejected as
 * {@link WikiSyncException#ERROR_CODE_RESPONSE}. Non-2xx responses, connection problems and
 * malformed bodies are mapped to typed {@link WikiSyncException}s.
 *
 * <p>Limitations: only this single list contract is supported — separate detail/content or
 * pagination endpoints, attachments and inherited page permissions are not handled.
 */
public final class HttpWikiSource implements WikiSource {

    private static final String JSON = "application/json";

    private final WikiProperties properties;
    private final String normalizedBaseUrl;
    private final HttpClient httpClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public HttpWikiSource(WikiProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.normalizedBaseUrl = properties.baseUrl().replaceAll("/+$", "");
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @Override
    public List<WikiPage> fetchUpdatedSince(Instant since, boolean includeDeleted) {
        Objects.requireNonNull(since, "since");
        String url = normalizedBaseUrl + buildPath(since, includeDeleted);
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException failure) {
            throw responseError("Wiki request URL is invalid");
        }
        HttpRequest request = HttpRequest.newBuilder(uri)
                .GET()
                .timeout(properties.readTimeout())
                .header(properties.tokenHeader(), headerValue())
                .header("Accept", JSON)
                .build();
        HttpResponse<String> response = send(request);
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw new WikiSyncException(WikiSyncException.ERROR_CODE_HTTP,
                    "Wiki source returned HTTP " + status, status, isRetryable(status), null);
        }
        return parse(response.body());
    }

    /** Redacted representation: only endpoint settings appear, never the token. */
    @Override
    public String toString() {
        return "HttpWikiSource[baseUrl=" + normalizedBaseUrl
                + ", tokenHeader=" + properties.tokenHeader()
                + ", listPath=" + properties.listPath() + ']';
    }

    private String buildPath(Instant since, boolean includeDeleted) {
        String encodedSince = URLEncoder.encode(since.toString(), StandardCharsets.UTF_8)
                .replace("+", "%20");
        String path = properties.listPath()
                .replace("{since}", encodedSince)
                .replace("{includeDeleted}", Boolean.toString(includeDeleted));
        if (!includeDeleted && path.contains("includeDeleted=true")) {
            path = path.replace("includeDeleted=true", "includeDeleted=false");
        } else if (includeDeleted && path.contains("includeDeleted=false")) {
            path = path.replace("includeDeleted=false", "includeDeleted=true");
        }
        return path;
    }

    private String headerValue() {
        return properties.tokenPrefix() + properties.token();
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new WikiSyncException(WikiSyncException.ERROR_CODE_UNAVAILABLE,
                    "Wiki source request was interrupted", null, true, failure);
        } catch (IOException failure) {
            throw new WikiSyncException(WikiSyncException.ERROR_CODE_UNAVAILABLE,
                    "Wiki source is unavailable", null, true, failure);
        }
    }

    private List<WikiPage> parse(String body) {
        if (body == null || body.isBlank()) {
            throw responseError("Wiki response body is empty");
        }
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JsonProcessingException failure) {
            // Deliberately omit the raw body and parser detail so response content cannot leak.
            throw responseError("Wiki response could not be decoded");
        }
        if (root == null || !root.isArray()) {
            throw responseError("Wiki response must be a JSON array");
        }
        List<WikiPage> pages = new ArrayList<>(root.size());
        Set<String> seenPageIds = new HashSet<>();
        for (int index = 0; index < root.size(); index++) {
            JsonNode entry = root.get(index);
            if (entry == null || !entry.isObject()) {
                throw responseError("Wiki response entry " + index + " must be a JSON object");
            }
            WikiPage page = parsePage(entry, index);
            if (!seenPageIds.add(page.pageId())) {
                throw responseError("Wiki response contains duplicate pageId: " + page.pageId());
            }
            pages.add(page);
        }
        return List.copyOf(pages);
    }

    private WikiPage parsePage(JsonNode entry, int index) {
        try {
            String id = requiredText(entry, "id");
            String title = optionalText(entry, "title");
            String content = optionalText(entry, "content");
            Instant updatedAt = requiredInstant(entry, "updatedAt");
            boolean deleted = optionalBoolean(entry, "deleted", false);
            String space = optionalText(entry, "space");
            Map<String, String> dimensions = optionalDimensions(entry);
            Instant validFrom = optionalInstant(entry, "validFrom");
            Instant validUntil = optionalInstant(entry, "validUntil");
            TrustLevel trustLevel = optionalTrustLevel(entry);
            return new WikiPage(id, title, content, updatedAt, deleted, space, dimensions,
                    validFrom, validUntil, trustLevel);
        } catch (IllegalArgumentException failure) {
            throw responseError("Wiki response entry " + index + " is malformed: "
                    + redact(failure.getMessage()));
        }
    }

    private boolean isRetryable(int status) {
        return status == 429 || (status >= 500 && status < 600);
    }

    private WikiSyncException responseError(String message) {
        return new WikiSyncException(WikiSyncException.ERROR_CODE_RESPONSE, redact(message),
                null, false, null);
    }

    private String redact(String message) {
        if (message == null) {
            return "";
        }
        String token = properties.token();
        return token == null || token.isEmpty() ? message : message.replace(token, "***");
    }

    private static String requiredText(JsonNode entry, String field) {
        String value = optionalText(entry, field);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value;
    }

    private static String optionalText(JsonNode entry, String field) {
        JsonNode node = entry.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        return node.asText();
    }

    private static Map<String, String> optionalDimensions(JsonNode entry) {
        JsonNode node = entry.get("dimensions");
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("dimensions must be an object of strings");
        }
        Map<String, String> dimensions = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (!field.getValue().isTextual()) {
                throw new IllegalArgumentException(
                        "dimensions." + field.getKey() + " must be a string");
            }
            dimensions.put(field.getKey(), field.getValue().asText());
        }
        return dimensions;
    }

    private static boolean optionalBoolean(JsonNode entry, String field, boolean fallback) {
        JsonNode node = entry.get(field);
        if (node == null || node.isNull()) {
            return fallback;
        }
        if (!node.isBoolean()) {
            throw new IllegalArgumentException(field + " must be a boolean");
        }
        return node.asBoolean();
    }

    private static Instant requiredInstant(JsonNode entry, String field) {
        String text = requiredText(entry, field);
        return parseInstant(field, text.strip());
    }

    private static Instant optionalInstant(JsonNode entry, String field) {
        String text = optionalText(entry, field);
        if (text == null || text.isBlank()) {
            return null;
        }
        return parseInstant(field, text.strip());
    }

    private static Instant parseInstant(String field, String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException failure) {
            throw new IllegalArgumentException(field + " must be an ISO-8601 instant");
        }
    }

    private static TrustLevel optionalTrustLevel(JsonNode entry) {
        String text = optionalText(entry, "trustLevel");
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return TrustLevel.valueOf(text.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("trustLevel is not a supported value");
        }
    }
}
