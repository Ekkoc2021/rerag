package com.rerag.service.context;

import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Local conversation-message retriever backed by {@link ConversationStore#searchMessages}.
 * Matching is keyword-based and parameterized in the JDBC adapter, always bounded to the current
 * conversation and owner. Results respect the top-k and token budgets; items are sanitized again
 * before rendering.
 */
public final class DbConversationRetriever implements ContextRetriever {

    private static final int MAX_FETCH_MULTIPLIER = 4;
    private static final int MAX_FETCH_LIMIT = 50;

    private final ConversationStore store;
    private final TokenEstimator estimator;

    public DbConversationRetriever(ConversationStore store, TokenEstimator estimator) {
        this.store = Objects.requireNonNull(store, "store");
        this.estimator = Objects.requireNonNull(estimator, "estimator");
    }

    @Override
    public List<ContextItem> recall(RecallRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.maxTokens() <= 0 || request.query().isBlank()) {
            return List.of();
        }
        int fetchLimit = Math.min(MAX_FETCH_LIMIT,
                Math.max(request.topK() * MAX_FETCH_MULTIPLIER, request.topK()));
        List<ConversationMessage> matches = store.searchMessages(request.conversationId(),
                request.userId(), request.query(), fetchLimit);
        List<ContextItem> items = new ArrayList<>();
        int usedTokens = 0;
        for (ConversationMessage message : matches) {
            if (items.size() >= request.topK()) {
                break;
            }
            String content = ContextSanitizer.sanitizeMessage(message.content());
            if (content.isBlank()) {
                continue;
            }
            int tokens = estimator.estimate(content);
            if (tokens <= 0) {
                tokens = 1;
            }
            if (usedTokens + tokens > request.maxTokens()) {
                continue;
            }
            items.add(new ContextItem(message.messageId(), ContextSource.RECALLED,
                    message.seq(), message.role().name(), content, tokens,
                    ContextAssembler.PRIORITY_RECALLED, "local", message.createdAt()));
            usedTokens += tokens;
        }
        return List.copyOf(items);
    }
}
