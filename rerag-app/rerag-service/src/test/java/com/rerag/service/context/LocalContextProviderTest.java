package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationSummary;
import com.rerag.service.conversation.InMemoryConversationStore;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LocalContextProviderTest extends ContextProviderContract {

    private final InMemoryConversationStore store = new InMemoryConversationStore();
    private final CharBasedTokenEstimator estimator = new CharBasedTokenEstimator();
    private final ContextProperties properties = new ContextProperties(true, "local", 3, 60,
            40, 20, 80, false, 3, 20, true, false, null);

    @Override
    protected ContextProvider provider() {
        return new LocalContextProvider(store, manager(null, null));
    }

    @Override
    protected com.rerag.service.conversation.ConversationStore store() {
        return store;
    }

    @Override
    protected ContextProperties properties() {
        return properties;
    }

    private ContextManager manager(ContextRetriever retriever, ContextCompressor compressor) {
        return new ContextManager(store, retriever, compressor,
                new ContextAssembler(estimator, properties), estimator, properties);
    }

    @Override
    protected void seedLoadContext(Conversation conversation) {
        ContextProvider provider = provider();
        // Five 30-token messages: the recent-window budget trims the loaded context.
        provider.appendTurn(turn(conversation, 0L,
                "测".repeat(30), "测".repeat(30), "测".repeat(30), "测".repeat(30),
                "测".repeat(30)));
    }

    @Test
    void loadPreservesRecentMessagesAndRecallDegradationFlags() {
        Conversation conversation = store.create("alice", null, NOW);
        provider().appendTurn(turn(conversation, 0L, "早期消息", "回复"));
        ContextRetriever failing = request -> {
            throw new IllegalStateException("recall down");
        };
        ContextProperties recallProperties = new ContextProperties(true, "local", 6, 1200,
                1500, 400, 2000, true, 3, 300, true, false, null);
        LocalContextProvider withRecall = new LocalContextProvider(store,
                new ContextManager(store, failing, null,
                        new ContextAssembler(estimator, recallProperties), estimator,
                        recallProperties));

        ContextProviderResult result = withRecall.load(new LoadContextRequest(
                conversation.conversationId(), "alice", "查询", 2000, null));

        assertThat(result.recallAttempted()).isTrue();
        assertThat(result.recallFailed()).isTrue();
        assertThat(result.bundle().degraded()).isTrue();
        assertThat(result.bundle().degradedReason())
                .isEqualTo(ContextManager.DEGRADED_RECALL_FAILED);
        assertThat(result.bundle().items()).extracting(ContextItem::text)
                .contains("早期消息", "回复");
    }

    @Test
    void compactDelegatesToLocalCompressorAndReportsOutcome() {
        Conversation conversation = store.create("alice", null, NOW);
        Conversation updated = provider().appendTurn(turn(conversation, 0L,
                "消息一", "消息二", "消息三", "消息四")).conversation();
        ContextCompressor summarizer = request -> {
            long last = request.messages().get(request.messages().size() - 1).seq();
            ConversationSummary summary = new ConversationSummary(request.conversationId(),
                    last, "本地摘要", "test-summary-v1", "test-model", 4, request.now());
            return new CompressedContext(List.of(), summary, false, null, "test-summary-v1");
        };
        LocalContextProvider provider = new LocalContextProvider(store,
                manager(null, summarizer));

        ContextCompactionOutcome outcome = provider.compactWithOutcome(
                new CompactRequest(updated, NOW.plusSeconds(5)));

        assertThat(outcome.triggered()).isTrue();
        assertThat(outcome.attempted()).isTrue();
        assertThat(outcome.failed()).isFalse();
        assertThat(outcome.saved()).isTrue();
        assertThat(outcome.summary()).isNotNull();
        assertThat(outcome.summary().summary()).isEqualTo("本地摘要");
        assertThat(store.getSummary(conversation.conversationId())).isPresent();
    }

    @Test
    void compactReturnsEmptyWhenThresholdsAreNotCrossed() {
        Conversation conversation = store.create("alice", null, NOW);
        Conversation updated = provider().appendTurn(turn(conversation, 0L, "短消息"))
                .conversation();
        LocalContextProvider provider = new LocalContextProvider(store, manager(null, null));

        assertThat(provider.compact(new CompactRequest(updated, NOW))).isEmpty();
        ContextCompactionOutcome outcome = provider.compactWithOutcome(
                new CompactRequest(updated, NOW));
        assertThat(outcome.triggered()).isFalse();
        assertThat(outcome.attempted()).isFalse();
    }
}
