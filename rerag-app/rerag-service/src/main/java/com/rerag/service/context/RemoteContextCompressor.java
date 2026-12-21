package com.rerag.service.context;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.ConversationSummary;
import java.util.List;
import java.util.Objects;

/**
 * Third-party compression adapter implementing {@link ContextCompressor}.
 *
 * <p>{@code POST /context/compact} body {@code {conversationId, userId, messages:[{messageId,
 * seq, role, content, createdAt}], maxTokens, strategyVersion?}} returns {@code {"summary",
 * "coveredThroughSeq", "tokenCount"?, "strategy"?, "modelVersion"?}}. Response text is sanitized
 * and capped to the request summary budget, {@code coveredThroughSeq} must advance monotonically
 * and stay within the supplied messages, and optional {@code modelVersion} is preserved on the
 * stored summary. Any transport, status, shape or monotonicity failure falls back to the
 * deterministic {@link SlidingWindowCompressor} with {@code degraded=true} and reason
 * {@value #FALLBACK_REASON}, matching the existing compressor failure contract.
 */
public final class RemoteContextCompressor implements ContextCompressor {

    public static final String FALLBACK_REASON = "remote_compact_failed";
    public static final String METRIC_PROVIDER = "remote-compressor";
    public static final String DEFAULT_STRATEGY = "remote-context-v1";
    public static final String DEFAULT_STRATEGY_VERSION = "remote-context-v1";
    static final String PATH_COMPACT = "/context/compact";

    private final ExternalContextHttpClient client;
    private final TokenEstimator estimator;
    private final ConversationStore store;
    private final ContextMetrics metrics;
    private final SlidingWindowCompressor fallback;
    private final ObjectMapper mapper = new ObjectMapper();

    public RemoteContextCompressor(ExternalContextHttpClient client, TokenEstimator estimator,
                                   ConversationStore store, ContextMetrics metrics) {
        this.client = Objects.requireNonNull(client, "client");
        this.estimator = Objects.requireNonNull(estimator, "estimator");
        this.store = store;
        this.metrics = metrics == null ? ContextMetrics.noop() : metrics;
        this.fallback = new SlidingWindowCompressor(estimator);
    }

    @Override
    public CompressedContext compress(CompressRequest request) {
        Objects.requireNonNull(request, "request");
        try {
            return compressRemote(request);
        } catch (RuntimeException failure) {
            metrics.providerFailure(METRIC_PROVIDER);
            CompressedContext fallbackResult = fallback.compress(request);
            return new CompressedContext(fallbackResult.keptMessages(), null, true,
                    FALLBACK_REASON, SlidingWindowCompressor.STRATEGY);
        }
    }

    private CompressedContext compressRemote(CompressRequest request) {
        ObjectNode body = mapper.createObjectNode();
        body.put("conversationId", request.conversationId());
        body.put("userId", resolveUserId(request.conversationId()));
        ArrayNode messages = body.putArray("messages");
        for (ConversationMessage message : request.messages()) {
            ObjectNode encoded = messages.addObject();
            encoded.put("messageId", message.messageId());
            encoded.put("seq", message.seq());
            encoded.put("role", message.role().name());
            encoded.put("content", ContextSanitizer.sanitizeMessage(message.content()));
            encoded.put("createdAt", message.createdAt().toString());
        }
        body.put("maxTokens", request.summaryMaxTokens());
        body.put("strategyVersion", request.existingSummary() == null
                ? DEFAULT_STRATEGY_VERSION : request.existingSummary().strategy());
        JsonNode root = client.post(PATH_COMPACT, body);
        JsonNode object = ExternalContextJson.requireObject(root, "context compact response");
        String rawSummary = ExternalContextJson.requiredString(object, "summary");
        String summaryText = ContextSanitizer.capTokens(
                ContextSanitizer.sanitizeMessage(rawSummary), estimator,
                request.summaryMaxTokens());
        if (summaryText.isBlank()) {
            throw ExternalContextException.invalidResponse(
                    "context compact summary must not be blank");
        }
        long coveredThrough =
                ExternalContextJson.requiredNonNegativeLong(object, "coveredThroughSeq");
        long lastSeq = request.messages().stream().mapToLong(ConversationMessage::seq)
                .max().orElse(0L);
        if (coveredThrough <= 0 || coveredThrough > lastSeq) {
            throw ExternalContextException.invalidResponse(
                    "context compact coveredThroughSeq is out of range");
        }
        ConversationSummary existing = request.existingSummary();
        if (existing != null && coveredThrough <= existing.coveredThroughSeq()) {
            throw ExternalContextException.invalidResponse(
                    "context compact coveredThroughSeq must advance monotonically");
        }
        Integer tokenCount = ExternalContextJson.optionalNonNegativeInt(object, "tokenCount");
        String strategy = ExternalContextJson.optionalIdentifier(object, "strategy", 64);
        if (strategy == null) {
            strategy = DEFAULT_STRATEGY;
        }
        String modelVersion = ExternalContextJson.optionalIdentifier(object, "modelVersion", 128);
        int tokens = tokenCount == null ? estimator.estimate(summaryText) : tokenCount;
        ConversationSummary summary = new ConversationSummary(request.conversationId(),
                coveredThrough, summaryText, strategy, modelVersion, tokens, request.now());
        List<ConversationMessage> remaining = request.messages().stream()
                .filter(message -> message.seq() > coveredThrough)
                .toList();
        List<ConversationMessage> kept = CompressionWindows.split(remaining, estimator,
                request.recentWindowMessages(), request.recentWindowTokens()).kept();
        return new CompressedContext(kept, summary, false, null, strategy);
    }

    private String resolveUserId(String conversationId) {
        if (store == null) {
            return "";
        }
        return store.findById(conversationId).map(Conversation::userId).orElse("");
    }

    @Override
    public String toString() {
        return "RemoteContextCompressor[client=" + client + ']';
    }
}
