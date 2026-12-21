package com.rerag.service.conversation;

import java.util.List;
import java.util.Objects;

/** Result of an atomic turn append: the updated conversation and the messages with seqs. */
public record AppendTurnResult(Conversation conversation, List<ConversationMessage> messages) {

    public AppendTurnResult {
        Objects.requireNonNull(conversation, "conversation");
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
    }
}
