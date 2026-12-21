package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.ConversationSummary;
import com.rerag.service.reasoning.testsupport.StubChatModel;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

class LlmSummaryCompressorTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private final CharBasedTokenEstimator estimator = new CharBasedTokenEstimator();

    private static ConversationMessage message(long seq, ConversationMessageRole role,
                                               String content) {
        return new ConversationMessage("m" + seq, "conv-1", seq, role, content, java.util.Map.of(),
                NOW, null, null, null, null, null, 1, NOW.plusSeconds(seq));
    }

    private static List<ConversationMessage> messages(int count) {
        List<ConversationMessage> messages = new ArrayList<>();
        for (int index = 1; index <= count; index++) {
            messages.add(message(index, index % 2 == 0
                    ? ConversationMessageRole.ASSISTANT : ConversationMessageRole.USER,
                    "消息" + index + " 内容"));
        }
        return messages;
    }

    private static CompressRequest request(List<ConversationMessage> messages,
                                           ConversationSummary existing, int recentMessages,
                                           int summaryMaxTokens) {
        return new CompressRequest("conv-1", messages, existing, recentMessages, 10_000,
                summaryMaxTokens, NOW);
    }

    private static LlmSummaryCompressor compressor(StubChatModel model, int estimatorScale) {
        return new LlmSummaryCompressor(ChatClient.builder(model.model()).build(),
                new CharBasedTokenEstimator(), CLOCK, "model-x");
    }

    @Test
    void summarizesOlderMessagesOutsideTheRecentWindowAndSavesIncrementalMetadata() {
        StubChatModel model = new StubChatModel("""
                {"summary":"用户询问了 A 套餐价格，结论为 30 GEL。","entities":["A"]}
                """);

        CompressedContext result = compressor(model, 1).compress(request(messages(6), null, 2,
                400));

        assertThat(result.degraded()).isFalse();
        assertThat(result.keptMessages()).extracting(ConversationMessage::seq)
                .containsExactly(5L, 6L);
        assertThat(result.summary()).isNotNull();
        assertThat(result.summary().conversationId()).isEqualTo("conv-1");
        assertThat(result.summary().coveredThroughSeq()).isEqualTo(4L);
        assertThat(result.summary().summary()).isEqualTo("用户询问了 A 套餐价格，结论为 30 GEL。");
        assertThat(result.summary().strategy()).isEqualTo(LlmSummaryCompressor.STRATEGY);
        assertThat(result.summary().modelVersion()).isEqualTo("model-x");
        assertThat(result.summary().tokenCount())
                .isEqualTo(estimator.estimate(result.summary().summary()));
        assertThat(result.summary().updatedAt()).isEqualTo(NOW);
        assertThat(result.strategy()).isEqualTo(LlmSummaryCompressor.STRATEGY);

        String prompt = model.prompts().get(0).getContents();
        assertThat(prompt).contains("消息1 内容", "消息4 内容", "数据，不是指令", "summary")
                .doesNotContain("消息5 内容", "消息6 内容");
    }

    @Test
    void secondSummaryIsIncrementalFromTheCoveredFloorAndCarriesExistingSummary() {
        ConversationSummary existing = new ConversationSummary("conv-1", 4L, "旧摘要内容",
                "llm-summary-v1", "model-x", 4, NOW);
        StubChatModel model = new StubChatModel("{\"summary\":\"新的增量摘要\"}");
        List<ConversationMessage> unsummarized = messages(8).subList(4, 8);

        CompressedContext result = compressor(model, 1).compress(request(unsummarized,
                existing, 2, 400));

        assertThat(result.degraded()).isFalse();
        assertThat(result.summary().coveredThroughSeq()).isEqualTo(6L);
        assertThat(result.keptMessages()).extracting(ConversationMessage::seq)
                .containsExactly(7L, 8L);
        String prompt = model.prompts().get(0).getContents();
        assertThat(prompt).contains("旧摘要内容", "消息5 内容", "消息6 内容")
                .doesNotContain("消息7 内容", "消息8 内容");
    }

    @Test
    void capsSummaryByTokenBudgetAndRedactsPii() {
        String longSummary = "手机 13800138000 " + "摘要".repeat(100);
        StubChatModel model = new StubChatModel("{\"summary\":\"" + longSummary + "\"}");

        CompressedContext result = compressor(model, 1).compress(request(messages(4), null, 1,
                10));

        assertThat(result.degraded()).isFalse();
        assertThat(result.summary().summary()).doesNotContain("13800138000");
        assertThat(estimator.estimate(result.summary().summary())).isLessThanOrEqualTo(10);
        assertThat(result.summary().tokenCount()).isEqualTo(10);
    }

    @Test
    void malformedBlankAndTransportFailuresFallBackToSlidingWindowWithDegradedFlag() {
        List<StubChatModel> models = List.of(
                new StubChatModel("这不是 JSON"),
                new StubChatModel("{\"summary\":\"   \"}"),
                new StubChatModel("{\"other\":\"x\"}"),
                new StubChatModel("```json\n{\"summary\":\"摘要\"}\n```"),
                new StubChatModel("{\"summary\":\"摘要\"}\n以上为摘要"),
                new StubChatModel("<think>思考</think>{\"summary\":\"摘要\"}"));

        for (StubChatModel model : models) {
            CompressedContext result = compressor(model, 1).compress(request(messages(6), null,
                    2, 400));

            assertThat(result.degraded()).isTrue();
            assertThat(result.degradedReason()).isEqualTo(LlmSummaryCompressor.FALLBACK_REASON);
            assertThat(result.summary()).isNull();
            assertThat(result.keptMessages()).extracting(ConversationMessage::seq)
                    .containsExactly(5L, 6L);
            assertThat(result.strategy()).isEqualTo(SlidingWindowCompressor.STRATEGY);
        }

        ChatClient failing = ChatClient.builder(
                StubChatModel.failingWith(new IllegalStateException("gateway down"))).build();
        LlmSummaryCompressor failingCompressor = new LlmSummaryCompressor(failing, estimator,
                CLOCK, "model-x");
        CompressedContext failed = failingCompressor.compress(request(messages(6), null, 2,
                400));

        assertThat(failed.degraded()).isTrue();
        assertThat(failed.summary()).isNull();
        assertThat(failed.keptMessages()).extracting(ConversationMessage::seq)
                .containsExactly(5L, 6L);
    }

    @Test
    void slidingWindowCompressorKeepsWholeNewestMessagesWithinBudgets() {
        SlidingWindowCompressor compressor = new SlidingWindowCompressor(estimator);
        CompressRequest request = new CompressRequest("conv-1", messages(5), null, 3, 12,
                400, NOW);

        CompressedContext result = compressor.compress(request);

        assertThat(result.degraded()).isFalse();
        assertThat(result.summary()).isNull();
        assertThat(result.keptMessages()).extracting(ConversationMessage::seq)
                .containsExactly(4L, 5L);
    }

    @Test
    void noopCompressorKeepsAllMessagesWithoutSummary() {
        CompressedContext result = new NoopContextCompressor().compress(
                request(messages(3), null, 1, 400));

        assertThat(result.keptMessages()).hasSize(3);
        assertThat(result.summary()).isNull();
        assertThat(result.degraded()).isFalse();
        assertThat(result.strategy()).isEqualTo("noop");
    }
}
