package com.rerag.service.context;

import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationSummary;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Input to a {@link ContextCompressor}: the unsummarized messages after the stored summary floor
 * and the active budget/trigger settings. {@code existingSummary} is null before the first
 * summary and otherwise provides the text to carry forward incrementally.
 */
public record CompressRequest(
        String conversationId,
        List<ConversationMessage> messages,
        ConversationSummary existingSummary,
        int recentWindowMessages,
        int recentWindowTokens,
        int summaryMaxTokens,
        Instant now) {

    public CompressRequest {
        if (Objects.requireNonNull(conversationId, "conversationId").isBlank()) {
            throw new IllegalArgumentException("conversationId must not be blank");
        }
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        for (ConversationMessage message : messages) {
            Objects.requireNonNull(message, "messages must not contain null");
        }
        if (summaryMaxTokens <= 0) {
            throw new IllegalArgumentException("summaryMaxTokens must be positive");
        }
        Objects.requireNonNull(now, "now");
    }
}
