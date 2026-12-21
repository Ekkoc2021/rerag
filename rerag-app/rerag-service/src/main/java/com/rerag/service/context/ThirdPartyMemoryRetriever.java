package com.rerag.service.context;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * HTTP adapter for third-party memory recall.
 *
 * <p>{@code POST /context/recall} body {@code {conversationId, userId, query, topK, maxTokens}}
 * returns {@code {"items":[{"id","seq"?,"role","text","score"?}]}}. The outbound query is
 * sanitized (PII redacted, control characters stripped, length capped) before sending. The
 * request is scoped to the caller's conversation and identity; returned items are validated,
 * sanitized, capped by {@code topK}/token budget and mapped to {@code RECALLED} context only
 * (never evidence). A
 * missing endpoint (404/405) is treated as an optional capability and yields an empty list; all
 * other failures increment the provider failure counter and throw {@link ExternalContextException}
 * so {@link ContextManager} records degraded recall and continues.
 */
public final class ThirdPartyMemoryRetriever implements ContextRetriever {

    public static final String METRIC_PROVIDER = "external-recall";
    public static final String PROVIDER_NAME = "third-party";
    static final String PATH_RECALL = "/context/recall";

    private final ExternalContextHttpClient client;
    private final TokenEstimator estimator;
    private final ContextMetrics metrics;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();

    public ThirdPartyMemoryRetriever(ExternalContextHttpClient client, TokenEstimator estimator,
                                     ContextMetrics metrics, Clock clock) {
        this.client = Objects.requireNonNull(client, "client");
        this.estimator = Objects.requireNonNull(estimator, "estimator");
        this.metrics = metrics == null ? ContextMetrics.noop() : metrics;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Override
    public List<ContextItem> recall(RecallRequest request) {
        Objects.requireNonNull(request, "request");
        String sanitizedQuery = ContextSanitizer.sanitizeMessage(request.query());
        if (request.maxTokens() <= 0 || sanitizedQuery.isBlank()) {
            return List.of();
        }
        ObjectNode body = mapper.createObjectNode();
        body.put("conversationId", request.conversationId());
        body.put("userId", request.userId());
        body.put("query", sanitizedQuery);
        body.put("topK", request.topK());
        body.put("maxTokens", request.maxTokens());
        JsonNode root;
        try {
            root = client.post(PATH_RECALL, body);
        } catch (ExternalContextException failure) {
            if (failure.isUnsupportedEndpoint()) {
                return List.of();
            }
            metrics.providerFailure(METRIC_PROVIDER);
            throw failure;
        }
        try {
            return parse(root, request);
        } catch (ExternalContextException failure) {
            metrics.providerFailure(METRIC_PROVIDER);
            throw failure;
        }
    }

    private List<ContextItem> parse(JsonNode root, RecallRequest request) {
        JsonNode object = ExternalContextJson.requireObject(root, "context recall response");
        JsonNode array = ExternalContextJson.requireArray(object, "items");
        List<ContextItem> items = new ArrayList<>();
        int usedTokens = 0;
        Instant now = clock.instant();
        for (int index = 0; index < array.size() && items.size() < request.topK(); index++) {
            JsonNode entry = array.get(index);
            if (entry == null || !entry.isObject()) {
                throw ExternalContextException.invalidResponse(
                        "context recall item must be a JSON object");
            }
            String id = ExternalContextJson.requiredIdentifier(entry, "id", 256);
            String role = ExternalContextJson.requiredIdentifier(entry, "role", 64);
            String rawText = ExternalContextJson.requiredString(entry, "text");
            Long seq = ExternalContextJson.optionalNonNegativeLong(entry, "seq");
            ExternalContextJson.validateOptionalFiniteNumber(entry, "score");
            String text = ContextSanitizer.sanitizeMessage(rawText);
            if (text.isBlank()) {
                continue;
            }
            int tokens = estimator.estimate(text);
            if (tokens <= 0) {
                tokens = 1;
            }
            if (usedTokens + tokens > request.maxTokens()) {
                continue;
            }
            items.add(new ContextItem(id, ContextSource.RECALLED, seq, role, text, tokens,
                    ContextAssembler.PRIORITY_RECALLED, PROVIDER_NAME, now));
            usedTokens += tokens;
        }
        return List.copyOf(items);
    }

    @Override
    public String toString() {
        return "ThirdPartyMemoryRetriever[client=" + client + ']';
    }
}
