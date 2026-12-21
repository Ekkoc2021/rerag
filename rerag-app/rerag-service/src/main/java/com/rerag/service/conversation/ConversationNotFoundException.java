package com.rerag.service.conversation;

import com.rerag.common.ReragException;

/**
 * The conversation does not exist, is archived, or belongs to another identity. All three cases
 * deliberately share one error so the API cannot probe for conversations it cannot access.
 */
public final class ConversationNotFoundException extends ReragException {

    public static final String ERROR_CODE = "RERAG_CONVERSATION_NOT_FOUND";

    public ConversationNotFoundException() {
        super(ERROR_CODE, "Conversation not found");
    }
}
