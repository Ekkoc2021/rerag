package com.rerag.service.conversation;

/** Lifecycle state of a conversation. Archived conversations are soft-deleted. */
public enum ConversationStatus {
    ACTIVE,
    ARCHIVED
}
