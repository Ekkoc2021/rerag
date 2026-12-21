package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.rerag.service.conversation.AppendTurnCommand;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationMessageDraft;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.ConversationSummary;
import com.rerag.service.conversation.InMemoryConversationStore;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RemoteContextCompressorTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");
    private static final String API_KEY = "secret-compact-key";

    private FakeContextHttpServer server;
    private InMemoryConversationStore store;
    private CharBasedTokenEstimator estimator;
    private RecordingMetrics metrics;

    @BeforeEach
    void setUp() throws Exception {
        server = FakeContextHttpServer.start();
        store = new InMemoryConversationStore();
        estimator = new CharBasedTokenEstimator();
        metrics = new RecordingMetrics();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private RemoteContextCompressor compressor(Duration requestTimeout) {
        ExternalContextHttpClient client = new ExternalContextHttpClient(server.url(), API_KEY,
                Duration.ofSeconds(2), requestTimeout);
        return new RemoteContextCompressor(client, estimator, store, metrics);
    }

    private CompressRequest request(ConversationSummary existing) {
        Conversation conversation = store.create("alice", null, NOW);
        List<String> contents = List.of("消息一", "手机 13800138000", "消息三", "消息四");
        Conversation current = conversation;
        for (int index = 0; index < contents.size(); index++) {
            long seq = index + 1;
            ConversationMessageRole role = seq % 2 == 1
                    ? ConversationMessageRole.USER : ConversationMessageRole.ASSISTANT;
            current = store.appendTurn(new AppendTurnCommand(
                    conversation.conversationId(), "alice", current.version(),
                    List.of(new ConversationMessageDraft(role, contents.get(index),
                            java.util.Map.of(), NOW.plusSeconds(seq), null, null, null, null,
                            null, 1)),
                    java.util.Map.of(), NOW.plusSeconds(seq))).conversation();
        }
        List<ConversationMessage> messages = store.listMessages(conversation.conversationId(),
                0L, 10);
        return new CompressRequest(conversation.conversationId(), messages, existing, 2, 50,
                20, NOW.plusSeconds(10));
    }

    @Test
    void postsDocumentedRequestWithRedactedMessagesAndBuildsSummary() {
        server.respond("/context/compact", 200, """
                {"summary":"远程摘要 13800138000","coveredThroughSeq":2,
                 "tokenCount":6,"strategy":"remote-v1","modelVersion":"model-a"}
                """);

        CompressedContext result = compressor(Duration.ofSeconds(5)).compress(request(null));

        FakeContextHttpServer.Request sent = server.requests("/context/compact").get(0);
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.header("api-key")).isEqualTo(API_KEY);
        JsonNode body = sent.json();
        assertThat(body.path("conversationId").asText()).isNotBlank();
        assertThat(body.path("userId").asText()).isEqualTo("alice");
        assertThat(body.path("maxTokens").asInt()).isEqualTo(20);
        assertThat(body.path("strategyVersion").asText())
                .isEqualTo(RemoteContextCompressor.DEFAULT_STRATEGY_VERSION);
        JsonNode messages = body.path("messages");
        assertThat(messages).hasSize(4);
        assertThat(messages.get(0).path("messageId").asText()).isNotBlank();
        assertThat(messages.get(0).path("seq").asLong()).isEqualTo(1L);
        assertThat(messages.get(0).path("role").asText()).isEqualTo("USER");
        assertThat(messages.get(0).path("content").asText()).isEqualTo("消息一");
        assertThat(messages.get(0).path("createdAt").asText()).isNotBlank();
        assertThat(messages.get(1).path("content").asText()).contains("[手机号]")
                .doesNotContain("13800138000");

        assertThat(result.degraded()).isFalse();
        assertThat(result.degradedReason()).isNull();
        assertThat(result.strategy()).isEqualTo("remote-v1");
        assertThat(result.keptMessages()).extracting(ConversationMessage::seq)
                .containsExactly(3L, 4L);
        ConversationSummary summary = result.summary();
        assertThat(summary.coveredThroughSeq()).isEqualTo(2L);
        assertThat(summary.summary()).contains("[手机号]").doesNotContain("13800138000");
        assertThat(summary.tokenCount()).isEqualTo(6);
        assertThat(summary.strategy()).isEqualTo("remote-v1");
        assertThat(summary.modelVersion()).isEqualTo("model-a");
        assertThat(metrics.failures()).isEmpty();
    }

    @Test
    void capsSummaryByConfiguredTokensAndDefaultsMissingMetadata() {
        server.respond("/context/compact", 200,
                "{\"summary\":\"" + "摘".repeat(100) + "\",\"coveredThroughSeq\":4}");

        CompressedContext result = compressor(Duration.ofSeconds(5)).compress(request(null));

        assertThat(result.degraded()).isFalse();
        assertThat(result.summary().tokenCount()).isLessThanOrEqualTo(20);
        assertThat(estimator.estimate(result.summary().summary())).isLessThanOrEqualTo(20);
        assertThat(result.summary().strategy())
                .isEqualTo(RemoteContextCompressor.DEFAULT_STRATEGY);
        assertThat(result.summary().modelVersion()).isNull();
        assertThat(result.keptMessages()).isEmpty();
    }

    @Test
    void acceptsMonotonicSequenceAboveExistingSummary() {
        server.respond("/context/compact", 200,
                "{\"summary\":\"新摘要\",\"coveredThroughSeq\":3}");
        ConversationSummary existing = new ConversationSummary("placeholder", 2L, "旧摘要",
                "llm-summary-v1", "model", 3, NOW);

        CompressedContext result = compressor(Duration.ofSeconds(5)).compress(request(existing));

        assertThat(result.degraded()).isFalse();
        assertThat(result.summary().coveredThroughSeq()).isEqualTo(3L);
        assertThat(result.summary().summary()).isEqualTo("新摘要");
    }

    @Test
    void non2xxAndTimeoutFallBackToSlidingWindowWithDegradedReason() {
        server.respond("/context/compact", 503, "{\"error\":\"down\"}");
        CompressedContext failed = compressor(Duration.ofSeconds(5)).compress(request(null));

        assertThat(failed.degraded()).isTrue();
        assertThat(failed.degradedReason())
                .isEqualTo(RemoteContextCompressor.FALLBACK_REASON);
        assertThat(failed.strategy()).isEqualTo(SlidingWindowCompressor.STRATEGY);
        assertThat(failed.summary()).isNull();
        assertThat(failed.keptMessages()).extracting(ConversationMessage::seq)
                .containsExactly(3L, 4L);
        assertThat(metrics.failures()).contains(RemoteContextCompressor.METRIC_PROVIDER);

        server.on("/context/compact", sent ->
                FakeContextHttpServer.Response.delayed(200,
                        "{\"summary\":\"x\",\"coveredThroughSeq\":2}", 1_000));
        CompressedContext timeout = compressor(Duration.ofMillis(150)).compress(request(null));
        assertThat(timeout.degraded()).isTrue();
        assertThat(timeout.degradedReason())
                .isEqualTo(RemoteContextCompressor.FALLBACK_REASON);
        assertThat(metrics.failures()).hasSize(2);
    }

    @Test
    void malformedShapesAndNonMonotonicSummariesFallBack() {
        List<String> malformed = new ArrayList<>(List.of(
                "not-json",
                "{}",
                "{\"summary\":\"\",\"coveredThroughSeq\":2}",
                "{\"summary\":\"x\"}",
                "{\"summary\":\"x\",\"coveredThroughSeq\":\"2\"}",
                "{\"summary\":\"x\",\"coveredThroughSeq\":0}",
                "{\"summary\":\"x\",\"coveredThroughSeq\":5}",
                "{\"summary\":\"x\",\"coveredThroughSeq\":2,\"tokenCount\":-1}",
                "{\"summary\":\"x\",\"coveredThroughSeq\":2,\"tokenCount\":\"two\"}",
                "{\"summary\":\"x\",\"coveredThroughSeq\":2,\"strategy\":\"bad\\u0001\"}",
                "{\"summary\":\"x\",\"coveredThroughSeq\":2,\"modelVersion\":\"bad\\u0001\"}",
                "{\"summary\":\"\\u0001\\u0002\",\"coveredThroughSeq\":2}"));
        RemoteContextCompressor compressor = compressor(Duration.ofSeconds(5));
        for (String body : malformed) {
            server.respond("/context/compact", 200, body);
            int before = metrics.failures().size();
            CompressedContext result = compressor.compress(request(null));
            assertThat(result.degraded()).as("body %s", body).isTrue();
            assertThat(result.degradedReason()).as("body %s", body)
                    .isEqualTo(RemoteContextCompressor.FALLBACK_REASON);
            assertThat(result.summary()).as("body %s", body).isNull();
            assertThat(metrics.failures()).hasSize(before + 1)
                    .contains(RemoteContextCompressor.METRIC_PROVIDER);
        }
        server.respond("/context/compact", 200,
                "{\"summary\":\"重复覆盖\",\"coveredThroughSeq\":2}");
        ConversationSummary existing = new ConversationSummary("placeholder", 2L, "旧摘要",
                "llm-summary-v1", "model", 3, NOW);
        CompressedContext nonMonotonic = compressor.compress(request(existing));
        assertThat(nonMonotonic.degraded()).isTrue();
        assertThat(nonMonotonic.degradedReason())
                .isEqualTo(RemoteContextCompressor.FALLBACK_REASON);
        assertThat(nonMonotonic.summary()).isNull();
    }

    private static final class RecordingMetrics implements ContextMetrics {

        private final List<String> failures = new CopyOnWriteArrayList<>();

        @Override
        public void providerFailure(String provider) {
            failures.add(provider);
        }

        List<String> failures() {
            return List.copyOf(failures);
        }
    }
}
