package com.rerag.service.conversation;

import com.rerag.service.retrieval.Dimensions;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable conversation header. {@code lastDimensions} holds only server-validated dimensions
 * from the last completed turn; {@code lastSeq} is the highest message sequence allocated so far;
 * {@code version} is the optimistic concurrency token incremented by every append or archive.
 */
public record Conversation(
        String conversationId,
        String userId,
        String title,
        Map<String, String> lastDimensions,
        long lastSeq,
        ConversationStatus status,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    public Conversation {
        conversationId = ConversationChecks.requireTextWithin(conversationId, "conversationId",
                ConversationChecks.MAX_ID_CODE_POINTS);
        userId = ConversationChecks.requireText(userId, "userId");
        title = ConversationChecks.nullableTitle(title);
        lastDimensions = Dimensions.of(lastDimensions == null ? Map.of() : lastDimensions);
        ConversationChecks.requireNonNegative(lastSeq, "lastSeq");
        Objects.requireNonNull(status, "status");
        createdAt = ConversationChecks.requireInstant(createdAt, "createdAt");
        updatedAt = ConversationChecks.requireInstant(updatedAt, "updatedAt");
        ConversationChecks.requireNonNegative(version, "version");
    }

    public boolean ownedBy(String identity) {
        return userId.equals(identity);
    }
}
