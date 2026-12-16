package com.rerag.service.retrieval.es;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rerag.service.retrieval.RetrievalUnavailableException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;

/**
 * Minimal HTTP transport for the Elasticsearch REST API using the JDK client and Jackson. The
 * index mapping is created lazily and idempotently on the first operation.
 */
public final class ElasticsearchClient {

    private static final String JSON = "application/json";

    private final ElasticsearchProperties properties;
    private final String baseUrl;
    private final String authorization;
    private final HttpClient httpClient;
    private final ObjectMapper mapper = new ObjectMapper();
    private volatile boolean indexEnsured;

    ElasticsearchClient(ElasticsearchProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.baseUrl = normalizeBaseUrl(properties.url());
        this.authorization = authorizationHeader(properties);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    String index() {
        return properties.index();
    }

    String indexPath() {
        return encodeSegment(properties.index());
    }

    void ensureIndex() {
        if (indexEnsured) {
            return;
        }
        synchronized (this) {
            if (indexEnsured) {
                return;
            }
            String body = writeJson(ElasticsearchQueryBuilder.indexMapping());
            HttpResponse<String> response = sendRaw("PUT", "/" + indexPath(), body, JSON,
                    "create index");
            int status = response.statusCode();
            if (isSuccess(status)) {
                indexEnsured = true;
                return;
            }
            if (status == 400
                    && responseHasErrorType(response, "resource_already_exists_exception")) {
                indexEnsured = true;
                return;
            }
            throw failure(response, "create index");
        }
    }

    JsonNode sendForJson(String method, String path, String body, String contentType,
                         String operation) {
        return parseJson(sendForSuccessResponse(method, path, body, contentType, operation).body(),
                operation);
    }

    void sendForSuccess(String method, String path, String body, String contentType,
                        String operation) {
        sendForSuccessResponse(method, path, body, contentType, operation);
    }

    String writeJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new RetrievalUnavailableException(
                    "Elasticsearch request could not be encoded", failure);
        }
    }

    JsonNode parseJson(String body, String operation) {
        try {
            return mapper.readTree(body);
        } catch (JsonProcessingException failure) {
            throw new RetrievalUnavailableException(
                    "Elasticsearch " + operation + " response could not be decoded", failure);
        }
    }

    private HttpResponse<String> sendForSuccessResponse(String method, String path, String body,
                                                        String contentType, String operation) {
        HttpResponse<String> response = sendRaw(method, path, body, contentType, operation);
        requireSuccess(response, operation);
        return response;
    }

    private void requireSuccess(HttpResponse<String> response, String operation) {
        if (!isSuccess(response.statusCode())) {
            throw failure(response, operation);
        }
    }

    RetrievalUnavailableException failure(HttpResponse<String> response, String operation) {
        return new RetrievalUnavailableException(
                "Elasticsearch " + operation + " returned HTTP " + response.statusCode(), null);
    }

    boolean isVersionConflict(HttpResponse<String> response) {
        return response.statusCode() == 409
                || responseHasErrorType(response, "version_conflict_engine_exception");
    }

    boolean responseHasErrorType(HttpResponse<String> response, String expected) {
        String body = response.body();
        if (body == null || body.isBlank()) {
            return false;
        }
        try {
            return errorTypeMatches(mapper.readTree(body), expected);
        } catch (JsonProcessingException failure) {
            return false;
        }
    }

    static boolean errorTypeMatches(JsonNode root, String expected) {
        if (root == null || root.isNull()) {
            return false;
        }
        JsonNode error = root.has("error") ? root.get("error") : root;
        if (error == null || !error.isObject()) {
            return false;
        }
        if (expected.equals(error.path("type").asText())) {
            return true;
        }
        JsonNode rootCause = error.path("root_cause");
        if (rootCause.isArray()) {
            for (JsonNode cause : rootCause) {
                if (expected.equals(cause.path("type").asText())) {
                    return true;
                }
            }
        }
        return false;
    }

    HttpResponse<String> sendRaw(String method, String path, String body,
                                 String contentType, String operation) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(properties.requestTimeout())
                .header("Accept", JSON);
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", contentType);
            builder.method(method, HttpRequest.BodyPublishers.ofString(body,
                    StandardCharsets.UTF_8));
        }
        try {
            return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(
                    StandardCharsets.UTF_8));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new RetrievalUnavailableException(
                    "Elasticsearch " + operation + " was interrupted", failure);
        } catch (IOException failure) {
            throw new RetrievalUnavailableException(
                    "Elasticsearch " + operation + " request failed", failure);
        }
    }

    private static boolean isSuccess(int status) {
        return status >= 200 && status < 300;
    }

    private static String normalizeBaseUrl(String url) {
        String normalized = url.strip();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(normalized);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("rerag.elasticsearch.url is not a valid URI", failure);
        }
        String scheme = uri.getScheme();
        if (uri.getHost() == null || scheme == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException(
                    "rerag.elasticsearch.url must be an http(s) URL");
        }
        return normalized;
    }

    private static String authorizationHeader(ElasticsearchProperties properties) {
        if (properties.apiKey() != null) {
            return "ApiKey " + properties.apiKey();
        }
        if (properties.username() != null) {
            String credentials = properties.username() + ":" + properties.password();
            String encoded = Base64.getEncoder().encodeToString(
                    credentials.getBytes(StandardCharsets.UTF_8));
            return "Basic " + encoded;
        }
        return null;
    }

    static String encodeSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
