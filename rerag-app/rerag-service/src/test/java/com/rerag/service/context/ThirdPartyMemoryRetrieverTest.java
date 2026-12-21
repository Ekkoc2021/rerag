package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ThirdPartyMemoryRetrieverTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String API_KEY = "secret-recall-key";

    private FakeContextHttpServer server;
    private CharBasedTokenEstimator estimator;
    private RecordingMetrics metrics;

    @BeforeEach
    void setUp() throws Exception {
        server = FakeContextHttpServer.start();
        estimator = new CharBasedTokenEstimator();
        metrics = new RecordingMetrics();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private ThirdPartyMemoryRetriever retriever(Duration requestTimeout) {
        ExternalContextHttpClient client = new ExternalContextHttpClient(server.url(), API_KEY,
                Duration.ofSeconds(2), requestTimeout);
        return new ThirdPartyMemoryRetriever(client, estimator, metrics, CLOCK);
    }

    @Test
    void recallPostsDocumentedRequestAndMapsValidatedItems() {
        server.respond("/context/recall", 200, """
                {"items":[
                  {"id":"m1","seq":2,"role":"USER",
                   "text":"订单 X9 手机 13800138000\\u0001","score":0.9},
                  {"id":"m2","seq":1,"role":"ASSISTANT","text":"处理回复"}
                ]}
                """);
        RecallRequest request = new RecallRequest("conv-1", "alice", "订单 X9", 3, 300);

        List<ContextItem> items = retriever(Duration.ofSeconds(5)).recall(request);

        assertThat(server.requests("/context/recall")).hasSize(1);
        FakeContextHttpServer.Request sent = server.requests("/context/recall").get(0);
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.header("content-type")).isEqualTo("application/json");
        assertThat(sent.header("api-key")).isEqualTo(API_KEY);
        JsonNode body = sent.json();
        assertThat(body.path("conversationId").asText()).isEqualTo("conv-1");
        assertThat(body.path("userId").asText()).isEqualTo("alice");
        assertThat(body.path("query").asText()).isEqualTo("订单 X9");
        assertThat(body.path("topK").asInt()).isEqualTo(3);
        assertThat(body.path("maxTokens").asInt()).isEqualTo(300);

        assertThat(items).hasSize(2);
        assertThat(items).allSatisfy(item -> {
            assertThat(item.source()).isEqualTo(ContextSource.RECALLED);
            assertThat(item.provider()).isEqualTo("third-party");
            assertThat(item.priority()).isEqualTo(ContextAssembler.PRIORITY_RECALLED);
            assertThat(item.createdAt()).isEqualTo(NOW);
        });
        assertThat(items.get(0).id()).isEqualTo("m1");
        assertThat(items.get(0).seq()).isEqualTo(2L);
        assertThat(items.get(0).role()).isEqualTo("USER");
        assertThat(items.get(0).text()).contains("[手机号]").doesNotContain("13800138000")
                .doesNotContain("\u0001");
        assertThat(metrics.failures()).isEmpty();
    }

    @Test
    void recallSanitizesQueryBeforeSendingToExternalService() {
        server.respond("/context/recall", 200, "{\"items\":[]}");
        String rawQuery = "订单 13800138000 alice@example.com 11010119900307123X \u0001 "
                + "x".repeat(5000);

        retriever(Duration.ofSeconds(5)).recall(
                new RecallRequest("conv-1", "alice", rawQuery, 3, 300));

        String sent = server.requests("/context/recall").get(0).json().path("query").asText();
        assertThat(sent).contains("[手机号]", "[邮箱]", "[证件号]")
                .doesNotContain("13800138000")
                .doesNotContain("alice@example.com")
                .doesNotContain("11010119900307123X")
                .doesNotContain("\u0001");
        assertThat(sent.codePointCount(0, sent.length()))
                .isLessThanOrEqualTo(ContextSanitizer.MAX_STORED_MESSAGE_CODE_POINTS);
    }

    @Test
    void recallEnforcesTopKAndTokenBudget() {
        server.respond("/context/recall", 200, """
                {"items":[
                  {"id":"m1","role":"USER","text":"第一二"},
                  {"id":"m2","role":"USER","text":"第三四"},
                  {"id":"m3","role":"USER","text":"第五六"}
                ]}
                """);

        List<ContextItem> topK = retriever(Duration.ofSeconds(5)).recall(
                new RecallRequest("conv-1", "alice", "query", 2, 300));
        assertThat(topK).extracting(ContextItem::id).containsExactly("m1", "m2");

        List<ContextItem> budget = retriever(Duration.ofSeconds(5)).recall(
                new RecallRequest("conv-1", "alice", "query", 3, 3));
        assertThat(budget).extracting(ContextItem::id).containsExactly("m1");
        assertThat(budget.stream().mapToInt(ContextItem::tokenEstimate).sum())
                .isLessThanOrEqualTo(3);
    }

    @Test
    void invalidResponsesThrowTypedExceptionAndRecordProviderFailure() {
        List<String> malformed = new ArrayList<>(List.of(
                "not-json",
                "{}",
                "{\"items\":\"bad\"}",
                "{\"items\":[{\"role\":\"USER\",\"text\":\"t\"}]}",
                "{\"items\":[{\"id\":\"m1\",\"role\":\"USER\"}]}",
                "{\"items\":[{\"id\":\"m1\",\"text\":\"t\"}]}",
                "{\"items\":[{\"id\":\"m1\",\"role\":\"USER\",\"text\":\"t\",\"seq\":-1}]}",
                "{\"items\":[{\"id\":\"m1\",\"role\":\"USER\",\"text\":\"t\",\"seq\":\"2\"}]}",
                "{\"items\":[{\"id\":\"m1\",\"role\":\"USER\",\"text\":\"t\",\"score\":\"high\"}]}",
                "{\"items\":[{\"id\":\"bad\\u0001\",\"role\":\"USER\",\"text\":\"t\"}]}"));
        ThirdPartyMemoryRetriever retriever = retriever(Duration.ofSeconds(5));
        RecallRequest request = new RecallRequest("conv-1", "alice", "query", 3, 300);
        for (String body : malformed) {
            server.respond("/context/recall", 200, body);
            int before = metrics.failures().size();
            assertThatThrownBy(() -> retriever.recall(request))
                    .as("body %s", body)
                    .isInstanceOf(ExternalContextException.class);
            assertThat(metrics.failures()).hasSize(before + 1)
                    .contains(ThirdPartyMemoryRetriever.METRIC_PROVIDER);
        }
    }

    @Test
    void non2xxAndTimeoutThrowTypedExceptionAndRecordMetric() {
        server.respond("/context/recall", 503, "{\"error\":\"down\"}");
        ThirdPartyMemoryRetriever retriever = retriever(Duration.ofSeconds(5));
        RecallRequest request = new RecallRequest("conv-1", "alice", "query", 3, 300);

        assertThatThrownBy(() -> retriever.recall(request))
                .isInstanceOf(ExternalContextException.class)
                .hasMessageContaining("HTTP 503")
                .hasMessageNotContaining(API_KEY);
        assertThat(metrics.failures()).contains(ThirdPartyMemoryRetriever.METRIC_PROVIDER);

        server.on("/context/recall", sent ->
                FakeContextHttpServer.Response.delayed(200, "{\"items\":[]}", 1_000));
        ThirdPartyMemoryRetriever shortTimeout = retriever(Duration.ofMillis(150));
        assertThatThrownBy(() -> shortTimeout.recall(request))
                .isInstanceOf(ExternalContextException.class);
        assertThat(metrics.failures()).hasSize(2);
    }

    @Test
    void unsupportedEndpointReturnsEmptyWithoutFailureMetric() {
        server.respond("/context/recall", 404, "{\"error\":\"not found\"}");

        List<ContextItem> items = retriever(Duration.ofSeconds(5)).recall(
                new RecallRequest("conv-1", "alice", "query", 3, 300));

        assertThat(items).isEmpty();
        assertThat(metrics.failures()).isEmpty();
    }

    @Test
    void blankQueryOrZeroBudgetSkipsHttpCall() {
        ThirdPartyMemoryRetriever retriever = retriever(Duration.ofSeconds(5));

        assertThat(retriever.recall(new RecallRequest("conv-1", "alice", "   ", 3, 300)))
                .isEmpty();
        assertThat(retriever.recall(new RecallRequest("conv-1", "alice", "query", 3, 0)))
                .isEmpty();
        assertThat(server.requests()).isEmpty();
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
