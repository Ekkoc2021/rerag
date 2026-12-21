package com.rerag.service.context;

import com.rerag.service.conversation.AppendTurnCommand;
import com.rerag.service.conversation.ConversationMessageDraft;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * One completed turn handed to a {@link ContextProvider}. The local conversation store is always
 * authoritative: providers persist this record locally and may additionally mirror it to an
 * external memory service on a best-effort basis.
 */
public record TurnRecord(String conversationId, String userId, long expectedVersion,
                         List<ConversationMessageDraft> messages,
                         Map<String, String> lastDimensions, Instant now) {

    public TurnRecord {
        AppendTurnCommand validated = new AppendTurnCommand(conversationId, userId,
                expectedVersion, messages, lastDimensions, now);
        conversationId = validated.conversationId();
        userId = validated.userId();
        messages = validated.messages();
        lastDimensions = validated.lastDimensions();
    }

    public AppendTurnCommand toCommand() {
        return new AppendTurnCommand(conversationId, userId, expectedVersion, messages,
                lastDimensions, now);
    }
}
