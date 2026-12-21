package com.rerag.service.context;

import com.rerag.service.conversation.ConversationSummary;

/** Post-turn compaction facts exposed to the answer metrics. */
public record ContextCompactionOutcome(boolean triggered, boolean attempted, boolean failed,
                                       boolean saved, ConversationSummary summary) {

    public static ContextCompactionOutcome notTriggered() {
        return new ContextCompactionOutcome(false, false, false, false, null);
    }
}
