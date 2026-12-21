package com.rerag.boot.api;

import java.time.Instant;

/** Public identity of a newly created conversation. */
public record ConversationCreateResponse(String conversationId, Instant createdAt) {
}
