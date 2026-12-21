package com.rerag.service.conversation;

import com.rerag.service.retrieval.Dimensions;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * Input for one message inside an atomic {@link ConversationStore#appendTurn} call. The store
 * allocates the message id, sequence and creation timestamp.
 */
public record ConversationMessageDraft(
        ConversationMessageRole role,
        String content,
        Map<String, String> dimensions,
        Instant asOf,
        String outcome,
        String refusalReason,
        String citationsJson,
        String traceId,
        String requestId,
        int tokenEstimate,
        String requestHash) {

    /** Backwards-compatible constructor before request_hash was added. */
    public ConversationMessageDraft(ConversationMessageRole role, String content,
                                    Map<String, String> dimensions, Instant asOf, String outcome,
                                    String refusalReason, String citationsJson, String traceId,
                                    String requestId, int tokenEstimate) {
        this(role, content, dimensions, asOf, outcome, refusalReason, citationsJson, traceId,
                requestId, tokenEstimate, null);
    }

    public ConversationMessageDraft {
        Objects.requireNonNull(role, "role");
        if (content == null) {
            throw new IllegalArgumentException("content must not be null");
        }
        ConversationChecks.rejectNul(content, "content");
        if (role == ConversationMessageRole.USER && content.isBlank()) {
            throw new IllegalArgumentException("user message content must not be blank");
        }
        dimensions = Dimensions.of(dimensions == null ? Map.of() : dimensions);
        asOf = ConversationChecks.truncateToMicros(asOf);
        outcome = ConversationChecks.optionalText(outcome, "outcome");
        refusalReason = ConversationChecks.optionalText(refusalReason, "refusalReason");
        citationsJson = ConversationChecks.optionalText(citationsJson, "citationsJson");
        traceId = ConversationChecks.optionalText(traceId, "traceId");
        requestId = ConversationChecks.optionalText(requestId, "requestId");
        requestHash = ConversationChecks.optionalText(requestHash, "requestHash");
        ConversationChecks.requireNonNegative(tokenEstimate, "tokenEstimate");
    }
}
