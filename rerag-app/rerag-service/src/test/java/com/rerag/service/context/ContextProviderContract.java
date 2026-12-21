package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationMessageDraft;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.ConversationNotFoundException;
import com.rerag.service.conversation.ConversationStore;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Shared behavioral contract for every {@link ContextProvider} implementation: bounded load
 * shapes, local authoritative turn persistence, conversation isolation and ownership checks.
 */
abstract class ContextProviderContract {

    protected static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    protected abstract ContextProvider provider();

    protected abstract ConversationStore store();

    protected abstract ContextProperties properties();

    /** Seeds context that the provider under test should load for this conversation. */
    protected abstract void seedLoadContext(Conversation conversation);

    @Test
    void loadReturnsBoundedBundleWithFingerprintAndNeverCurrentQuestion() {
        Conversation conversation = store().create("alice", null, NOW);
        seedLoadContext(conversation);

        ContextProviderResult result = provider().load(new LoadContextRequest(
                conversation.conversationId(), "alice", "当前问题",
                properties().totalMaxTokens(), null));

        ContextBundle bundle = result.bundle();
        assertThat(bundle).isNotNull();
        assertThat(bundle.contextFingerprint()).isNotBlank();
        assertThat(bundle.totalTokens()).isLessThanOrEqualTo(properties().totalMaxTokens());
        assertThat(bundle.items()).isNotEmpty();
        assertThat(bundle.items()).allSatisfy(item -> {
            assertThat(item.text()).isNotNull().doesNotContain("\u0000");
            assertThat(item.text()).doesNotContain("当前问题");
        });
    }

    @Test
    void budgetIsRespectedForOversizedContext() {
        Conversation conversation = store().create("alice", null, NOW);
        seedLoadContext(conversation);

        ContextProviderResult result = provider().load(new LoadContextRequest(
                conversation.conversationId(), "alice", "预算问题",
                properties().totalMaxTokens(), null));

        assertThat(result.bundle().totalTokens())
                .isLessThanOrEqualTo(properties().totalMaxTokens());
        assertThat(result.bundle().items()).allSatisfy(item ->
                assertThat(item.tokenEstimate()).isLessThanOrEqualTo(
                        properties().totalMaxTokens()));
    }

    @Test
    void appendTurnPersistsLocallyWithAssignedSequencesAndReturnsTheResult() {
        Conversation conversation = store().create("alice", null, NOW);

        AppendTurnResult first = provider().appendTurn(turn(conversation, 0L,
                "第一轮问题", "第一轮回答"));
        assertThat(first.conversation().version()).isEqualTo(1L);
        assertThat(first.messages()).extracting(ConversationMessage::seq)
                .containsExactly(1L, 2L);

        AppendTurnResult second = provider().appendTurn(turn(first.conversation(), 1L,
                "第二轮问题", "第二轮回答"));
        assertThat(second.messages()).extracting(ConversationMessage::seq)
                .containsExactly(3L, 4L);

        List<ConversationMessage> stored = store().listMessages(
                conversation.conversationId(), 0L, 10);
        assertThat(stored).extracting(ConversationMessage::content)
                .containsExactly("第一轮问题", "第一轮回答", "第二轮问题", "第二轮回答");
    }

    @Test
    void conversationsAreIsolated() {
        Conversation first = store().create("alice", null, NOW);
        Conversation second = store().create("alice", null, NOW);
        provider().appendTurn(turn(first, 0L, "隔离标记甲", "隔离回答甲"));

        ContextProviderResult loaded = provider().load(new LoadContextRequest(
                second.conversationId(), "alice", "隔离标记甲", 80, null));

        assertThat(store().listMessages(second.conversationId(), 0L, 10)).isEmpty();
        assertThat(loaded.bundle().items()).extracting(ContextItem::text)
                .noneMatch(text -> text.contains("隔离标记甲"));
    }

    @Test
    void loadRejectsForeignConversationAndAppendEnforcesOwnership() {
        Conversation conversation = store().create("alice", null, NOW);
        TurnRecord foreignTurn = new TurnRecord(conversation.conversationId(), "bob", 0L,
                List.of(new ConversationMessageDraft(ConversationMessageRole.USER, "越权",
                        Map.of(), NOW, null, null, null, null, null, 1)),
                Map.of(), NOW.plusSeconds(1));

        assertThatThrownBy(() -> provider().load(new LoadContextRequest(
                conversation.conversationId(), "bob", "问题", 80, null)))
                .isInstanceOf(ConversationNotFoundException.class);
        assertThatThrownBy(() -> provider().appendTurn(foreignTurn))
                .isInstanceOf(ConversationNotFoundException.class);
    }

    protected static TurnRecord turn(Conversation conversation, long expectedVersion,
                                     String... contents) {
        List<ConversationMessageDraft> drafts = new java.util.ArrayList<>();
        long nextSeq = conversation.lastSeq();
        for (String content : contents) {
            nextSeq++;
            ConversationMessageRole role = nextSeq % 2 == 1
                    ? ConversationMessageRole.USER : ConversationMessageRole.ASSISTANT;
            drafts.add(new ConversationMessageDraft(role, content, Map.of(), NOW,
                    null, null, null, null, null, 1));
        }
        return new TurnRecord(conversation.conversationId(), conversation.userId(),
                expectedVersion, drafts, Map.of(), NOW.plusSeconds(1));
    }
}
