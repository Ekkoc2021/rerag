package com.rerag.boot.api;

import java.time.Instant;
import java.util.Map;

/**
 * Sanitized stored message view returned by the conversation messages endpoint. Content is
 * already PII-redacted and bounded before persistence; it is re-sanitized for display.
 */
public record ConversationMessageResponse(
        String messageId,
        long seq,
        String role,
        String content,
        Map<String, String> dimensions,
        Instant asOf,
        String outcome,
        String refusalReason,
        String traceId,
        Instant createdAt) {
}
