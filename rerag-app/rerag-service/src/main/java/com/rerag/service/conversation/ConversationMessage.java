package com.rerag.service.conversation;

import com.rerag.service.retrieval.Dimensions;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable stored message in one conversation. {@code content} is already sanitized (PII
 * redacted and bounded) before persistence; {@code citationsJson} is the sanitized public
 * citation view captured on assistant messages. Optional metadata is null when not applicable.
 */
public record ConversationMessage(
        String messageId,
        String conversationId,
        long seq,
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
        Instant createdAt,
        String requestHash) {

    /** Backwards-compatible constructor before request_hash was added. */
    public ConversationMessage(String messageId, String conversationId, long seq,
                               ConversationMessageRole role, String content,
                               Map<String, String> dimensions, Instant asOf, String outcome,
                               String refusalReason, String citationsJson, String traceId,
                               String requestId, int tokenEstimate, Instant createdAt) {
        this(messageId, conversationId, seq, role, content, dimensions, asOf, outcome,
                refusalReason, citationsJson, traceId, requestId, tokenEstimate, createdAt,
                null);
    }

    public ConversationMessage {
        messageId = ConversationChecks.requireTextWithin(messageId, "messageId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        conversationId = ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        if (seq <= 0) {
            throw new IllegalArgumentException("seq must be positive");
        }
        Objects.requireNonNull(role, "role");
        content = ConversationChecks.optionalText(content, "content");
        if (content == null) {
            throw new IllegalArgumentException("content must not be null");
        }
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
        createdAt = ConversationChecks.truncateToMicros(
                ConversationChecks.requireInstant(createdAt, "createdAt"));
    }
}
