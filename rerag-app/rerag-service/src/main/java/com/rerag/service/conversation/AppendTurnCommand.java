package com.rerag.service.conversation;

import com.rerag.service.retrieval.Dimensions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One optimistic append of a completed turn. {@code expectedVersion} must match the stored
 * conversation version; the store atomically assigns consecutive sequence numbers to every
 * message and increments the version once for the whole turn.
 */
public record AppendTurnCommand(
        String conversationId,
        String userId,
        long expectedVersion,
        List<ConversationMessageDraft> messages,
        Map<String, String> lastDimensions,
        Instant now) {

    public AppendTurnCommand {
        conversationId = ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        userId = ConversationChecks.requireText(userId, "userId");
        ConversationChecks.requireNonNegative(expectedVersion, "expectedVersion");
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        if (messages.isEmpty()) {
            throw new IllegalArgumentException("messages must not be empty");
        }
        for (ConversationMessageDraft message : messages) {
            Objects.requireNonNull(message, "messages must not contain null");
        }
        lastDimensions = Dimensions.of(lastDimensions == null ? Map.of() : lastDimensions);
        now = Objects.requireNonNull(now, "now");
    }
}
