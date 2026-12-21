package com.rerag.service.context;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationSummary;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * HTTP adapter for a third-party context/memory service.
 *
 * <p>Documented minimal contract (JSON over HTTP, optional {@code api-key} header):
 * <ul>
 *   <li>{@code POST /context/load} with {@code {conversationId, userId, question,
 *       totalMaxTokens, summaryVersion?}} returning {@code {"items":[{"id","role","text",
 *       "tokenEstimate"?,"seq"?}], "summary"?}}. The outbound question is sanitized (PII
 *       redacted, control characters stripped, length capped) before sending. Returned items are
 *       always mapped to {@code EXTERNAL} context, sanitized, length-bounded and capped; a
 *       provider-supplied {@code tokenEstimate} is never trusted below the local estimator.
 *       Unknown fields such as dimensions are ignored. Conversations are ownership-checked
 *       against the local store before any network call.</li>
 *   <li>{@code POST /context/append} with {@code {conversationId, userId, messageId, role,
 *       content, createdAt}}. Best-effort: local persistence happens first and failures only
 *       increment metrics.</li>
 * </ul>
 * Any load failure (transport, timeout, non-2xx, malformed or invalid response) degrades to the
 * local provider bundle with {@code degraded=true} and reason
 * {@value #DEGRADED_PROVIDER_UNAVAILABLE}. The local conversation store remains authoritative
 * for ownership, messages and summaries.
 *
 * <p>Compaction is owned by the local {@link ContextManager} and the configured
 * {@link ContextCompressor} (including {@link RemoteContextCompressor} when
 * {@code rerag.context.compressor=remote|auto}); this provider delegates compaction locally and
 * never calls {@code POST /context/compact} itself. That keeps a single compaction owner and
 * avoids duplicate {@code /context/compact} calls in {@code mode=external} combined with
 * {@code compressor=remote}.
 */
public final class ExternalContextProvider implements ContextProvider {

    public static final int MAX_EXTERNAL_ITEMS = 20;
    public static final String DEGRADED_PROVIDER_UNAVAILABLE = "external_provider_unavailable";
    public static final String METRIC_PROVIDER = "external-provider";
    public static final String METRIC_APPEND = "external-append";

    static final String PATH_LOAD = "/context/load";
    static final String PATH_APPEND = "/context/append";

    private final LocalContextProvider local;
    private final ExternalContextHttpClient client;
    private final ContextAssembler assembler;
    private final TokenEstimator estimator;
    private final ContextMetrics metrics;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();

    public ExternalContextProvider(LocalContextProvider local, ExternalContextHttpClient client,
                                   ContextAssembler assembler, TokenEstimator estimator,
                                   ContextMetrics metrics, Clock clock) {
        this.local = Objects.requireNonNull(local, "local");
        this.client = Objects.requireNonNull(client, "client");
        this.assembler = Objects.requireNonNull(assembler, "assembler");
        this.estimator = Objects.requireNonNull(estimator, "estimator");
        this.metrics = metrics == null ? ContextMetrics.noop() : metrics;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Override
    public ContextProviderResult load(LoadContextRequest request) {
        Objects.requireNonNull(request, "request");
        local.requireOwnedConversation(request);
        try {
            return new ContextProviderResult(loadExternal(request));
        } catch (RuntimeException failure) {
            metrics.providerFailure(METRIC_PROVIDER);
            return fallbackToLocal(request);
        }
    }

    /** Fetches and assembles external-only context; throws on any provider failure. */
    ContextBundle loadExternal(LoadContextRequest request) {
        ObjectNode body = mapper.createObjectNode();
        body.put("conversationId", request.conversationId());
        body.put("userId", request.userId());
        body.put("question", ContextSanitizer.sanitizeMessage(request.question()));
        body.put("totalMaxTokens", request.totalMaxTokens());
        if (request.summaryVersion() != null && !request.summaryVersion().isBlank()) {
            body.put("summaryVersion", request.summaryVersion());
        }
        JsonNode root = client.post(PATH_LOAD, body);
        List<ContextItem> items = parseLoadResponse(root);
        return assembler.assemble(items, request.summaryVersion(), false, null);
    }

    private ContextProviderResult fallbackToLocal(LoadContextRequest request) {
        ContextProviderResult localResult = local.load(request);
        ContextBundle localBundle = localResult.bundle();
        ContextBundle degraded = assembler.assemble(localBundle.items(),
                localBundle.summaryVersion(), true, DEGRADED_PROVIDER_UNAVAILABLE);
        return new ContextProviderResult(degraded, localResult.recallAttempted(),
                localResult.recallFailed(), localResult.recalledCount());
    }

    private List<ContextItem> parseLoadResponse(JsonNode root) {
        JsonNode object = ExternalContextJson.requireObject(root, "context load response");
        JsonNode array = ExternalContextJson.requireArray(object, "items");
        List<ContextItem> items = new ArrayList<>();
        Instant now = clock.instant();
        for (int index = 0; index < array.size() && items.size() < MAX_EXTERNAL_ITEMS;
                index++) {
            JsonNode entry = array.get(index);
            if (entry == null || !entry.isObject()) {
                throw ExternalContextException.invalidResponse(
                        "context load item must be a JSON object");
            }
            String id = ExternalContextJson.requiredIdentifier(entry, "id", 256);
            String role = ExternalContextJson.requiredIdentifier(entry, "role", 64);
            String rawText = ExternalContextJson.requiredString(entry, "text");
            String text = ContextSanitizer.sanitizeMessage(rawText);
            Long seq = ExternalContextJson.optionalNonNegativeLong(entry, "seq");
            Integer tokenEstimate =
                    ExternalContextJson.optionalNonNegativeInt(entry, "tokenEstimate");
            if (text.isBlank()) {
                continue;
            }
            int estimated = estimator.estimate(text);
            int tokens = tokenEstimate == null ? estimated : Math.max(tokenEstimate, estimated);
            items.add(new ContextItem(id, ContextSource.EXTERNAL, seq, role, text, tokens,
                    ContextAssembler.PRIORITY_EXTERNAL, "external", now));
        }
        String summary = ExternalContextJson.optionalString(object, "summary");
        if (summary != null && items.size() < MAX_EXTERNAL_ITEMS) {
            String sanitized = ContextSanitizer.sanitizeMessage(summary);
            if (!sanitized.isBlank()) {
                items.add(new ContextItem("external-summary", ContextSource.EXTERNAL, null,
                        "SUMMARY", sanitized, estimator.estimate(sanitized),
                        ContextAssembler.PRIORITY_EXTERNAL, "external", now));
            }
        }
        return List.copyOf(items);
    }

    @Override
    public AppendTurnResult appendTurn(TurnRecord record) {
        Objects.requireNonNull(record, "record");
        AppendTurnResult localResult = local.appendTurn(record);
        appendExternal(localResult, record.userId());
        return localResult;
    }

    /** Mirrors already-persisted local messages to the external service without failing. */
    void appendExternal(AppendTurnResult localResult, String userId) {
        String conversationId = localResult.conversation().conversationId();
        for (ConversationMessage message : localResult.messages()) {
            ObjectNode body = mapper.createObjectNode();
            body.put("conversationId", conversationId);
            body.put("userId", userId);
            body.put("messageId", message.messageId());
            body.put("role", message.role().name());
            body.put("content", ContextSanitizer.sanitizeMessage(message.content()));
            body.put("createdAt", message.createdAt().toString());
            try {
                client.post(PATH_APPEND, body);
            } catch (ExternalContextException failure) {
                if (!failure.isUnsupportedEndpoint()) {
                    metrics.providerFailure(METRIC_APPEND);
                }
            } catch (RuntimeException failure) {
                metrics.providerFailure(METRIC_APPEND);
            }
        }
    }

    @Override
    public Optional<ConversationSummary> compact(CompactRequest request) {
        Objects.requireNonNull(request, "request");
        return Optional.ofNullable(compactWithOutcome(request).summary());
    }

    @Override
    public ContextCompactionOutcome compactWithOutcome(CompactRequest request) {
        Objects.requireNonNull(request, "request");
        return local.compactWithOutcome(request);
    }

    @Override
    public String toString() {
        return "ExternalContextProvider[client=" + client + ']';
    }
}
