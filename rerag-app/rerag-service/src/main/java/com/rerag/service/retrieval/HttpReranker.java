package com.rerag.service.retrieval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Thin HTTP client for a reranking gateway. Posts {@code {model, query, documents, top_n}} where
 * {@code top_n = min(limit, documents.size())}, and maps the response {@code results[].index}
 * entries back to the supplied candidates. The optional API key is sent in the {@code api-key}
 * header. Any transport, status or response-shape problem is reported as {@link RerankException}.
 */
public final class HttpReranker implements Reranker {

    private static final String JSON = "application/json";

    private final RerankProperties properties;
    private final HttpClient httpClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public HttpReranker(RerankProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @Override
    public List<EvidenceHit> rerank(String query, List<EvidenceHit> candidates, int limit) {
        return rank(query, candidates, limit, false);
    }

    @Override
    public List<EvidenceHit> rerank(EvidenceQuery query, List<EvidenceHit> candidates) {
        return rank(query.request().question(), candidates, query.request().limit(), query.useHeadings());
    }

    private List<EvidenceHit> rank(String query, List<EvidenceHit> candidates, int limit, boolean headings) {
        Objects.requireNonNull(candidates, "candidates");
        RetrievalChecks.requireText(query, "query");
        RetrievalChecks.requirePositive(limit, "limit");
        if (candidates.isEmpty()) {
            return List.of();
        }
        HttpResponse<String> response = send(query, candidates, limit, headings);
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw new RerankException("Rerank service returned HTTP " + status, null);
        }
        return parseResponse(response.body(), candidates, limit);
    }

    private HttpResponse<String> send(String query, List<EvidenceHit> candidates, int limit, boolean headings) {
        String body = writeRequest(query, candidates, limit, headings);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(properties.url()))
                .timeout(properties.requestTimeout())
                .header("Accept", JSON)
                .header("Content-Type", JSON)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (properties.apiKey() != null) {
            if (bailian()) builder.header("Authorization", "Bearer " + properties.apiKey());
            else builder.header("api-key", properties.apiKey());
        }
        try {
            return httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new RerankException("Rerank request was interrupted", failure);
        } catch (IOException failure) {
            throw new RerankException("Rerank request failed", failure);
        }
    }

    private boolean bailian() {
        return "https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank".equals(properties.url());
    }

    private String writeRequest(String query, List<EvidenceHit> candidates, int limit, boolean headings) {
        ObjectNode root = mapper.createObjectNode();
        root.put("model", properties.model());
        ObjectNode input = bailian() ? root.putObject("input") : root;
        input.put("query", query);
        ArrayNode documents = input.putArray("documents");
        for (var candidate : candidates) {
            String anchor = candidate.sourceAnchor();
            int offset = headings ? anchor.lastIndexOf("#L") : -1;
            String title = offset > 0 && offset <= 512 && anchor.substring(offset).matches("#L[0-9]+-L[0-9]+")
                    ? anchor.substring(0, offset).replace("/", " / ") + "\n" : "";
            documents.add(title + candidate.text());
        }
        ObjectNode params = bailian() ? root.putObject("parameters") : root;
        params.put("top_n", Math.min(limit, candidates.size()));
        try {
            return mapper.writeValueAsString(root);
        } catch (JsonProcessingException failure) {
            throw new RerankException("Rerank request could not be encoded", failure);
        }
    }

    private List<EvidenceHit> parseResponse(String body, List<EvidenceHit> candidates, int limit) {
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JsonProcessingException failure) {
            throw new RerankException("Rerank response could not be decoded", failure);
        }
        if (root != null && bailian()) root = root.get("output");
        JsonNode results = root == null ? null : root.get("results");
        if (results == null || !results.isArray()) {
            throw new RerankException("Rerank response is missing results", null);
        }
        if (results.isEmpty()) {
            throw new RerankException("Rerank response contains no results", null);
        }
        List<Ranked> ranked = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        boolean anyScore = false;
        boolean missingScore = false;
        int position = 0;
        for (JsonNode result : results) {
            Ranked entry = parseResult(result, candidates.size(), position++);
            if (!seen.add(entry.index())) {
                throw new RerankException("Rerank response contains duplicate indices", null);
            }
            if (entry.score() == null) {
                missingScore = true;
            } else {
                anyScore = true;
            }
            ranked.add(entry);
        }
        if (anyScore && missingScore) {
            throw new RerankException("Rerank response mixes scored and unscored results", null);
        }
        if (anyScore) {
            ranked.sort(Comparator.comparingDouble(Ranked::score).reversed()
                    .thenComparingInt(Ranked::position));
        }
        List<EvidenceHit> ordered = new ArrayList<>();
        for (Ranked entry : ranked) {
            if (ordered.size() == limit) {
                break;
            }
            ordered.add(candidates.get(entry.index()));
        }
        return List.copyOf(ordered);
    }

    private static Ranked parseResult(JsonNode result, int candidateCount, int position) {
        if (result == null || !result.isObject()) {
            throw new RerankException("Rerank result entry is not an object", null);
        }
        JsonNode indexNode = result.get("index");
        if (indexNode == null || !indexNode.isIntegralNumber() || !indexNode.canConvertToInt()) {
            throw new RerankException("Rerank result index is not an integer", null);
        }
        int index = indexNode.asInt();
        if (index < 0 || index >= candidateCount) {
            throw new RerankException("Rerank result index is out of range", null);
        }
        JsonNode scoreNode = result.get("relevance_score");
        Double score = null;
        if (scoreNode != null && !scoreNode.isNull()) {
            if (!scoreNode.isNumber()) {
                throw new RerankException("Rerank relevance_score is not numeric", null);
            }
            score = scoreNode.asDouble();
        }
        return new Ranked(index, score, position);
    }

    private record Ranked(int index, Double score, int position) {
    }
}
