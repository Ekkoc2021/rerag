package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.conversation.AppendTurnCommand;
import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationMessageDraft;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.ConversationSummary;
import com.rerag.service.conversation.InMemoryConversationStore;
import com.rerag.service.reasoning.testsupport.StubChatModel;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

class ContextManagerTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private final InMemoryConversationStore store = new InMemoryConversationStore();
    private final CharBasedTokenEstimator estimator = new CharBasedTokenEstimator();

    private static ContextProperties properties(boolean enabled, int recentMessages,
                                                int recentTokens, int summaryTriggerTokens,
                                                int summaryMaxTokens, int totalMaxTokens,
                                                boolean recallEnabled) {
        return new ContextProperties(enabled, "local", recentMessages, recentTokens,
                summaryTriggerTokens, summaryMaxTokens, totalMaxTokens, recallEnabled, 3, 300,
                true, false, null);
    }

    private Conversation append(Conversation conversation, String... contents) {
        Conversation current = conversation;
        for (String content : contents) {
            long nextSeq = current.lastSeq() + 1;
            Instant now = NOW.plusSeconds(nextSeq);
            ConversationMessageRole role = nextSeq % 2 == 1
                    ? ConversationMessageRole.USER : ConversationMessageRole.ASSISTANT;
            ConversationMessageDraft draft = new ConversationMessageDraft(role, content,
                    Map.of("city", "Tbilisi"), now, null, null, null, null, null, 1);
            AppendTurnResult result = store.appendTurn(new AppendTurnCommand(
                    current.conversationId(), current.userId(), current.version(),
                    List.of(draft), current.lastDimensions(), now));
            current = result.conversation();
        }
        return current;
    }

    private ContextManager manager(ContextProperties properties, ContextRetriever retriever,
                                   ContextCompressor compressor) {
        ContextAssembler assembler = new ContextAssembler(estimator, properties);
        return new ContextManager(store, retriever, compressor, assembler, estimator,
                properties);
    }

    @Test
    void loadAssemblesRecentWindowFromStoreWithoutCurrentQuestion() {
        Conversation conversation = append(store.create("alice", null, NOW),
                "消息一", "消息二", "消息三", "消息四");
        ContextProperties properties = properties(true, 2, 1200, 1500, 400, 2000, false);

        ContextManager.LoadedContext loaded = manager(properties, null, null)
                .load(conversation, "当前问题");

        assertThat(loaded.bundle().items()).extracting(ContextItem::seq)
                .containsExactly(3L, 4L);
        assertThat(loaded.bundle().items()).extracting(ContextItem::text)
                .containsExactly("消息三", "消息四");
        assertThat(loaded.bundle().items()).noneMatch(item -> item.text().equals("当前问题"));
        assertThat(loaded.bundle().strategy()).isEqualTo("recent");
        assertThat(loaded.recallAttempted()).isFalse();
    }

    @Test
    void loadIncludesSummaryAndOnlyMessagesAfterTheCoveredFloor() {
        Conversation conversation = append(store.create("alice", null, NOW),
                "消息一", "消息二", "消息三", "消息四");
        store.saveSummary(new ConversationSummary(conversation.conversationId(), 2L, "早期摘要",
                "llm-summary-v1", "model-a", 4, NOW.plusSeconds(5)));
        ContextProperties properties = properties(true, 10, 1200, 1500, 400, 2000, false);

        ContextManager.LoadedContext loaded = manager(properties, null, null)
                .load(conversation, "后续问题");

        assertThat(loaded.bundle().items()).extracting(ContextItem::source)
                .containsExactly(ContextSource.RECENT, ContextSource.RECENT,
                        ContextSource.SUMMARY);
        assertThat(loaded.bundle().items()).extracting(ContextItem::seq)
                .containsExactly(3L, 4L, 2L);
        assertThat(loaded.bundle().summaryVersion()).contains("llm-summary-v1").contains("2");
        assertThat(loaded.bundle().strategy()).isEqualTo("recent+summary");
    }

    @Test
    void recallRecoversAnOlderEntityDroppedFromTheRecentWindow() {
        Conversation conversation = append(store.create("alice", null, NOW),
                "订单 X9 需要退款处理", "消息二", "消息三", "消息四");
        ContextProperties properties = properties(true, 2, 1200, 1500, 400, 2000, true);
        DbConversationRetriever retriever = new DbConversationRetriever(store, estimator);

        ContextManager.LoadedContext loaded = manager(properties, retriever, null)
                .load(conversation, "订单 X9 怎么处理");

        assertThat(loaded.recallAttempted()).isTrue();
        assertThat(loaded.recallFailed()).isFalse();
        assertThat(loaded.recalledCount()).isEqualTo(1);
        assertThat(loaded.bundle().items())
                .anySatisfy(item -> {
                    assertThat(item.source()).isEqualTo(ContextSource.RECALLED);
                    assertThat(item.seq()).isEqualTo(1L);
                    assertThat(item.text()).contains("X9");
                });
        assertThat(loaded.bundle().items()).extracting(ContextItem::seq)
                .contains(1L, 3L, 4L);
        assertThat(loaded.bundle().strategy()).isEqualTo("recent+recall");
    }

    @Test
    void recallFailureIsFailOpenAndKeepsRecentContext() {
        Conversation conversation = append(store.create("alice", null, NOW),
                "消息一", "消息二", "消息三");
        ContextProperties properties = properties(true, 2, 1200, 1500, 400, 2000, true);
        ContextRetriever failing = request -> {
            throw new IllegalStateException("recall backend down");
        };

        ContextManager.LoadedContext loaded = manager(properties, failing, null)
                .load(conversation, "当前问题");

        assertThat(loaded.recallAttempted()).isTrue();
        assertThat(loaded.recallFailed()).isTrue();
        assertThat(loaded.bundle().items()).extracting(ContextItem::seq)
                .containsExactly(2L, 3L);
        assertThat(loaded.bundle().degraded()).isTrue();
        assertThat(loaded.bundle().degradedReason())
                .isEqualTo(ContextManager.DEGRADED_RECALL_FAILED);
    }

    @Test
    void compactionDoesNotTriggerForTokensBetweenRecentWindowAndSummaryTrigger() {
        Conversation conversation = append(store.create("alice", null, NOW),
                "测".repeat(1300));
        ContextProperties properties = properties(true, 6, 1200, 1500, 400, 2000, false);
        ContextManager manager = manager(properties, null, new NoopContextCompressor());

        ContextManager.CompactionResult result = manager.compact(conversation, NOW);

        assertThat(result.triggered()).isFalse();
        assertThat(result.attempted()).isFalse();
    }

    @Test
    void compactionStillTriggersWhenTokensExceedSummaryTriggerThreshold() {
        Conversation conversation = append(store.create("alice", null, NOW),
                "测".repeat(1600));
        ContextProperties properties = properties(true, 6, 1200, 1500, 400, 2000, false);
        ContextManager manager = manager(properties, null, new NoopContextCompressor());

        ContextManager.CompactionResult result = manager.compact(conversation, NOW);

        assertThat(result.triggered()).isTrue();
        assertThat(result.attempted()).isTrue();
    }

    @Test
    void compactionIsNotTriggeredBelowThresholdsOrWhenDisabled() {
        Conversation conversation = append(store.create("alice", null, NOW), "短消息");
        ContextProperties properties = properties(true, 6, 1200, 1500, 400, 2000, false);
        ContextManager manager = manager(properties, null, new NoopContextCompressor());

        assertThat(manager.compact(conversation, NOW).triggered()).isFalse();
        assertThat(manager(properties(false, 1, 1200, 1500, 400, 2000, false), null,
                new NoopContextCompressor()).compact(conversation, NOW).triggered()).isFalse();
    }

    @Test
    void compactionTriggeredByMessageCountRunsIncrementalSummaries() {
        Conversation conversation = append(store.create("alice", null, NOW),
                "消息一", "消息二", "消息三", "消息四");
        StubChatModel model = new StubChatModel("{\"summary\":\"摘要一\"}",
                "{\"summary\":\"摘要二\"}");
        LlmSummaryCompressor compressor = new LlmSummaryCompressor(
                ChatClient.builder(model.model()).build(), estimator, CLOCK, "model-x");
        ContextProperties properties = properties(true, 2, 1000, 1500, 400, 2000, false);
        ContextManager manager = manager(properties, null, compressor);

        ContextManager.CompactionResult first = manager.compact(conversation, NOW.plusSeconds(10));

        assertThat(first.triggered()).isTrue();
        assertThat(first.attempted()).isTrue();
        assertThat(first.failed()).isFalse();
        assertThat(first.saved()).isTrue();
        assertThat(first.summary().coveredThroughSeq()).isEqualTo(2L);
        assertThat(store.getSummary(conversation.conversationId()).orElseThrow().summary())
                .isEqualTo("摘要一");
        assertThat(model.prompts().get(0).getContents())
                .contains("消息一", "消息二").doesNotContain("消息三", "消息四");

        Conversation extended = append(conversation, "消息五", "消息六");
        ContextManager.CompactionResult second = manager.compact(extended, NOW.plusSeconds(20));

        assertThat(second.triggered()).isTrue();
        assertThat(second.failed()).isFalse();
        assertThat(second.summary().coveredThroughSeq()).isEqualTo(4L);
        assertThat(store.getSummary(conversation.conversationId()).orElseThrow().summary())
                .isEqualTo("摘要二");
        assertThat(model.prompts()).hasSize(2);
        assertThat(model.prompts().get(1).getContents())
                .contains("摘要一", "消息三", "消息四")
                .doesNotContain("消息五", "消息六");
    }

    @Test
    void compactionTriggeredByTokenThresholdSummarizesEverythingWhenWindowHoldsAll() {
        Conversation conversation = append(store.create("alice", null, NOW),
                "消息一测试内容", "消息二测试内容");
        StubChatModel model = new StubChatModel("{\"summary\":\"摘要\"}");
        LlmSummaryCompressor compressor = new LlmSummaryCompressor(
                ChatClient.builder(model.model()).build(), estimator, CLOCK, "model-x");
        ContextProperties properties = properties(true, 10, 1000, 5, 400, 2000, false);
        ContextManager manager = manager(properties, null, compressor);

        ContextManager.CompactionResult result = manager.compact(conversation, NOW);

        assertThat(result.triggered()).isTrue();
        assertThat(result.saved()).isTrue();
        assertThat(result.summary().coveredThroughSeq()).isEqualTo(2L);
    }

    @Test
    void compressorFailureFallsBackWithoutBlockingOrSavingASummary() {
        Conversation conversation = append(store.create("alice", null, NOW),
                "消息一", "消息二", "消息三", "消息四");
        ContextProperties properties = properties(true, 2, 1000, 1500, 400, 2000, false);
        ContextCompressor throwing = request -> {
            throw new IllegalStateException("compressor down");
        };

        ContextManager.CompactionResult result =
                manager(properties, null, throwing).compact(conversation, NOW);

        assertThat(result.triggered()).isTrue();
        assertThat(result.attempted()).isTrue();
        assertThat(result.failed()).isTrue();
        assertThat(result.saved()).isFalse();
        assertThat(result.summary()).isNull();
        assertThat(store.getSummary(conversation.conversationId())).isEmpty();
    }

    @Test
    void llmSummaryFailureIsDegradedAndSavesNothing() {
        Conversation conversation = append(store.create("alice", null, NOW),
                "消息一", "消息二", "消息三", "消息四");
        StubChatModel model = new StubChatModel("not json");
        LlmSummaryCompressor compressor = new LlmSummaryCompressor(
                ChatClient.builder(model.model()).build(), estimator, CLOCK, "model-x");
        ContextProperties properties = properties(true, 2, 1000, 1500, 400, 2000, false);

        ContextManager.CompactionResult result = manager(properties, null, compressor)
                .compact(conversation, NOW);

        assertThat(result.triggered()).isTrue();
        assertThat(result.failed()).isTrue();
        assertThat(result.saved()).isFalse();
        assertThat(result.summary()).isNull();
        assertThat(store.getSummary(conversation.conversationId())).isEmpty();
    }
}
