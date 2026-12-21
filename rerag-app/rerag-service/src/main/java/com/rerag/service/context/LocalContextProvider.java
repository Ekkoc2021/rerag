package com.rerag.service.context;

import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationNotFoundException;
import com.rerag.service.conversation.ConversationStatus;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.ConversationSummary;
import java.util.Objects;
import java.util.Optional;

/**
 * Local context provider: composes {@link ConversationStore} with {@link ContextManager}
 * (recent-window assembly, optional summary/recall and post-turn compaction). It preserves the
 * pre-Phase-3 local behavior and is also the authoritative persistence path reused by the
 * external and hybrid providers.
 */
public final class LocalContextProvider implements ContextProvider {

    private final ConversationStore store;
    private final ContextManager manager;

    public LocalContextProvider(ConversationStore store, ContextManager manager) {
        this.store = Objects.requireNonNull(store, "store");
        this.manager = Objects.requireNonNull(manager, "manager");
    }

    @Override
    public ContextProviderResult load(LoadContextRequest request) {
        Objects.requireNonNull(request, "request");
        Conversation conversation = requireOwnedConversation(request);
        ContextManager.LoadedContext loaded = manager.load(conversation, request.question());
        return new ContextProviderResult(loaded.bundle(), loaded.recallAttempted(),
                loaded.recallFailed(), loaded.recalledCount());
    }

    @Override
    public AppendTurnResult appendTurn(TurnRecord record) {
        Objects.requireNonNull(record, "record");
        return store.appendTurn(record.toCommand());
    }

    @Override
    public Optional<ConversationSummary> compact(CompactRequest request) {
        Objects.requireNonNull(request, "request");
        return Optional.ofNullable(
                manager.compact(request.conversation(), request.now()).summary());
    }

    @Override
    public ContextCompactionOutcome compactWithOutcome(CompactRequest request) {
        Objects.requireNonNull(request, "request");
        ContextManager.CompactionResult result =
                manager.compact(request.conversation(), request.now());
        return new ContextCompactionOutcome(result.triggered(), result.attempted(),
                result.failed(), result.saved(), result.summary());
    }

    /** Verifies ownership and active status before any provider reads conversation data. */
    Conversation requireOwnedConversation(LoadContextRequest request) {
        return store.findByIdAndOwner(request.conversationId(), request.userId())
                .filter(value -> value.status() == ConversationStatus.ACTIVE)
                .orElseThrow(ConversationNotFoundException::new);
    }

    ConversationStore store() {
        return store;
    }

    boolean shouldCompact(Conversation conversation) {
        return manager.shouldCompact(conversation);
    }
}
