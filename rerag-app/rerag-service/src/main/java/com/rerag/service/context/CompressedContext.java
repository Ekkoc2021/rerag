package com.rerag.service.context;

import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationSummary;
import java.util.List;
import java.util.Objects;

/**
 * Output of compression: the messages kept verbatim for the recent window, an optional new
 * summary to persist, and degradation metadata. A degraded result has no new summary and falls
 * back to the deterministic sliding window.
 */
public record CompressedContext(
        List<ConversationMessage> keptMessages,
        ConversationSummary summary,
        boolean degraded,
        String degradedReason,
        String strategy) {

    public CompressedContext {
        keptMessages = List.copyOf(Objects.requireNonNull(keptMessages, "keptMessages"));
        for (ConversationMessage message : keptMessages) {
            Objects.requireNonNull(message, "keptMessages must not contain null");
        }
        if (degraded && (degradedReason == null || degradedReason.isBlank())) {
            throw new IllegalArgumentException("a degraded result requires a degradation reason");
        }
        if (!degraded && degradedReason != null) {
            throw new IllegalArgumentException("a non-degraded result must not carry a reason");
        }
        if (Objects.requireNonNull(strategy, "strategy").isBlank()) {
            throw new IllegalArgumentException("strategy must not be blank");
        }
    }
}
