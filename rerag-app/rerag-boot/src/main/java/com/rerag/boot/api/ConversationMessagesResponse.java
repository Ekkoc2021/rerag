package com.rerag.boot.api;

import java.util.List;
import java.util.Objects;

/**
 * Ordered sanitized message list for one conversation. {@code truncated} is true when the
 * conversation has more messages than the per-response cap ({@value ConversationService#MAX_MESSAGES_PER_RESPONSE});
 * the newest messages are not included in that case.
 */
public record ConversationMessagesResponse(String conversationId,
                                           List<ConversationMessageResponse> messages,
                                           boolean truncated) {

    /** Backwards-compatible constructor for a complete (non-truncated) message list. */
    public ConversationMessagesResponse(String conversationId,
                                        List<ConversationMessageResponse> messages) {
        this(conversationId, messages, false);
    }

    public ConversationMessagesResponse {
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
    }
}
