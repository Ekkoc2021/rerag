package com.rerag.service.conversation;

/** A turn with the same request id already exists in this conversation; nothing was written. */
public final class ConversationIdempotencyConflictException extends RuntimeException {

    public ConversationIdempotencyConflictException(String message) {
        super(message);
    }
}
