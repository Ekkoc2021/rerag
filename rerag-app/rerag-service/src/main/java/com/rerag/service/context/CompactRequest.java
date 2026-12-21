package com.rerag.service.context;

import com.rerag.service.conversation.Conversation;
import java.time.Instant;
import java.util.Objects;

/** Request to compact a conversation after a completed turn. */
public record CompactRequest(Conversation conversation, Instant now) {

    public CompactRequest {
        Objects.requireNonNull(conversation, "conversation");
        Objects.requireNonNull(now, "now");
    }
}
