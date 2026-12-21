package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.conversation.AppendTurnCommand;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationMessageDraft;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.InMemoryConversationStore;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DbConversationRetrieverTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");
    private final InMemoryConversationStore store = new InMemoryConversationStore();
    private final CharBasedTokenEstimator estimator = new CharBasedTokenEstimator();
    private final DbConversationRetriever retriever = new DbConversationRetriever(store,
            estimator);

    private Conversation append(Conversation conversation, String content) {
        long seq = conversation.lastSeq() + 1;
        Instant now = NOW.plusSeconds(seq);
        return store.appendTurn(new AppendTurnCommand(conversation.conversationId(),
                conversation.userId(), conversation.version(),
                List.of(new ConversationMessageDraft(seq % 2 == 1
                        ? ConversationMessageRole.USER : ConversationMessageRole.ASSISTANT,
                        content, Map.of(), now, null, null, null, null, null, 1)),
                conversation.lastDimensions(), now)).conversation();
    }

    @Test
    void recallsMatchingMessagesScopedToOwnerAndConversationWithSanitizedText() {
        Conversation conversation = store.create("alice", null, NOW);
        conversation = append(conversation, "Order 12345 联系 13800138000");
        conversation = append(conversation, "无关内容");
        Conversation other = store.create("alice", null, NOW);
        append(other, "Order 12345 other conversation");

        List<ContextItem> items = retriever.recall(new RecallRequest(
                conversation.conversationId(), "alice", "12345 怎么处理", 3, 300));

        assertThat(items).singleElement().satisfies(item -> {
            assertThat(item.source()).isEqualTo(ContextSource.RECALLED);
            assertThat(item.seq()).isEqualTo(1L);
            assertThat(item.provider()).isEqualTo("local");
            assertThat(item.role()).isEqualTo("USER");
            assertThat(item.text()).doesNotContain("13800138000").contains("[手机号]");
            assertThat(item.tokenEstimate()).isEqualTo(estimator.estimate(item.text()));
        });
        assertThat(retriever.recall(new RecallRequest(conversation.conversationId(), "bob",
                "12345", 3, 300))).isEmpty();
        assertThat(retriever.recall(new RecallRequest(conversation.conversationId(), "alice",
                "没有匹配zzzz", 3, 300))).isEmpty();
    }

    @Test
    void respectsTopKAndTokenBudget() {
        Conversation conversation = store.create("alice", null, NOW);
        conversation = append(conversation, "keyword 第一段内容很长");
        conversation = append(conversation, "keyword 第二段内容很长");
        conversation = append(conversation, "keyword 第三段内容");

        List<ContextItem> topOne = retriever.recall(new RecallRequest(
                conversation.conversationId(), "alice", "keyword", 1, 300));
        List<ContextItem> budgeted = retriever.recall(new RecallRequest(
                conversation.conversationId(), "alice", "keyword", 10, 7));

        assertThat(topOne).hasSize(1);
        assertThat(topOne.get(0).seq()).isEqualTo(3L);
        assertThat(budgeted).isNotEmpty();
        assertThat(budgeted.stream().mapToInt(ContextItem::tokenEstimate).sum())
                .isLessThanOrEqualTo(7);
        assertThat(retriever.recall(new RecallRequest(conversation.conversationId(), "alice",
                "keyword", 3, 0))).isEmpty();
    }
}
