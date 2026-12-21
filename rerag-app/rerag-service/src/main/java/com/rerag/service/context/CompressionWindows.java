package com.rerag.service.context;

import com.rerag.service.conversation.ConversationMessage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Deterministic sliding-window split: keeps the newest contiguous messages that fit both the
 * message count and token budgets (whole messages only), and marks everything older as eligible
 * for summarization.
 */
public final class CompressionWindows {

    private CompressionWindows() {
    }

    public record Split(List<ConversationMessage> kept, List<ConversationMessage> older) {
    }

    public static Split split(List<ConversationMessage> messages, TokenEstimator estimator,
                              int maxMessages, int maxTokens) {
        List<ConversationMessage> ascending = new ArrayList<>(messages);
        ascending.sort(Comparator.comparingLong(ConversationMessage::seq));
        if (ascending.isEmpty() || maxMessages <= 0 || maxTokens <= 0) {
            return new Split(List.of(), List.copyOf(ascending));
        }
        int keepStart = ascending.size();
        int usedTokens = 0;
        for (int index = ascending.size() - 1; index >= 0; index--) {
            if (ascending.size() - keepStart >= maxMessages) {
                break;
            }
            int tokens = estimator.estimate(ascending.get(index).content());
            if (usedTokens + tokens > maxTokens) {
                break;
            }
            usedTokens += tokens;
            keepStart = index;
        }
        return new Split(List.copyOf(ascending.subList(keepStart, ascending.size())),
                List.copyOf(ascending.subList(0, keepStart)));
    }
}
