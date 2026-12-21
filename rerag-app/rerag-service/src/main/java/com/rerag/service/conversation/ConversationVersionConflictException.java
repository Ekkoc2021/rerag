package com.rerag.service.conversation;

/** Optimistic version mismatch while appending a turn; nothing was written. */
public final class ConversationVersionConflictException extends RuntimeException {

    public ConversationVersionConflictException(String message) {
        super(message);
    }
}
