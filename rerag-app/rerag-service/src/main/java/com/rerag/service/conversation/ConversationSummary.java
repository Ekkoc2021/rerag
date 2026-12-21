package com.rerag.service.conversation;

import java.time.Instant;
import java.util.Objects;

/**
 * Stored rolling summary for one conversation. {@code coveredThroughSeq} is monotonic in normal
 * operation and identifies the highest message sequence already folded into {@code summary};
 * {@code strategy} and optional {@code modelVersion} feed the context fingerprint.
 */
public record ConversationSummary(
        String conversationId,
        long coveredThroughSeq,
        String summary,
        String strategy,
        String modelVersion,
        int tokenCount,
        Instant updatedAt) {

    public ConversationSummary {
        conversationId = ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        ConversationChecks.requireNonNegative(coveredThroughSeq, "coveredThroughSeq");
        if (Objects.requireNonNull(summary, "summary").isBlank()) {
            throw new IllegalArgumentException("summary must not be blank");
        }
        ConversationChecks.rejectNul(summary, "summary");
        strategy = ConversationChecks.requireText(strategy, "strategy");
        modelVersion = ConversationChecks.optionalText(modelVersion, "modelVersion");
        ConversationChecks.requireNonNegative(tokenCount, "tokenCount");
        updatedAt = ConversationChecks.truncateToMicros(
                ConversationChecks.requireInstant(updatedAt, "updatedAt"));
    }
}
