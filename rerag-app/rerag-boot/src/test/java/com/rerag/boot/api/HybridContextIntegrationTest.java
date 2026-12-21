package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.rerag.service.cache.AnswerCache;
import com.rerag.service.context.ContextBundle;
import com.rerag.service.context.ContextItem;
import com.rerag.service.context.ContextSource;
import com.rerag.service.context.QueryRewriter;
import com.rerag.service.context.RewrittenQuery;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.identity.users.alice=retail",
        "rerag.identity.users.bob=private",
        "rerag.retrieval.mode=memory",
        "rerag.context.mode=hybrid",
        "rerag.context.external.api-key=integration-secret",
        "rerag.knowledge-spaces.spaces.retail.dimensions=product,region,channel",
        "rerag.knowledge-spaces.spaces.retail.required-dimensions=product,region,channel",
        "rerag.knowledge-spaces.spaces.private.dimensions=product,region,channel",
        "rerag.knowledge-spaces.spaces.private.required-dimensions=product,region,channel"
})
@Import(HybridContextIntegrationTest.TestConfig.class)
class HybridContextIntegrationTest {

    private static final String FULL_DIMS_A =
            "{\"product\":\"A\",\"region\":\"GE\",\"channel\":\"shop\"}";
    private static final String EXTERNAL_TEXT = "外部上下文：A 套餐线上价 999 GEL";
    private static final ContextFakeServer SERVER = ContextFakeServer.start();

    @DynamicPropertySource
    static void externalProperties(DynamicPropertyRegistry registry) {
        registry.add("rerag.context.external.base-url", SERVER::url);
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ChunkIndexWriter chunkIndexWriter;

    @Autowired
    private AnswerCache answerCache;

    @Autowired
    private ScriptedQueryRewriter rewriter;

    @Autowired
    private MeterRegistry meterRegistry;

    @MockitoBean
    private ChatModel chatModel;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        answerCache.invalidateAll();
        rewriter.reset();
        SERVER.reset();
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterAll
    static void stopServer() {
        SERVER.close();
    }

    @Test
    void followUpRewriteMergesExternalContextAndCitesOnlyLocalEvidence() throws Exception {
        seed("shop-a", "retail", "A", "shop", "营业厅办理 A 套餐当前资费 30 GEL");
        seed("online-a", "retail", "A", "online", "线上办理 A 套餐当前资费 25 GEL");
        rewriter.enqueue("A 套餐在营业厅办理多少钱？", "A 套餐在线上办理多少钱？");
        scriptModel(plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"),
                plan("A"), sufficient("e1"),
                answerJson("线上办理 A 套餐需要 25 GEL [e1]。", "e1"));
        String conversationId = createConversation();

        answer("alice", answerBody("A 套餐在营业厅办理多少钱？", FULL_DIMS_A,
                conversationId, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.citations[0].chunkId").value("shop-a"));

        answer("alice", answerBody("那线上呢？", "{\"channel\":\"online\"}", conversationId,
                null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.answer").value("线上办理 A 套餐需要 25 GEL [1]。"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].chunkId").value("online-a"))
                .andExpect(jsonPath("$.conversationId").value(conversationId));

        assertThat(rewriter.invocations()).hasSize(2);
        ContextBundle secondContext = rewriter.invocations().get(1).context();
        assertThat(secondContext.degraded()).isFalse();
        assertThat(secondContext.items()).extracting(ContextItem::source)
                .contains(ContextSource.RECENT, ContextSource.EXTERNAL);
        assertThat(secondContext.items()).extracting(ContextItem::text)
                .anyMatch(text -> text.contains("A 套餐在营业厅办理多少钱？"))
                .anyMatch(text -> text.contains("营业厅办理 A 套餐需要 30 GEL [1]。"))
                .anyMatch(text -> text.contains(EXTERNAL_TEXT));

        List<ContextFakeServer.RecordedRequest> loads = SERVER.requests("/context/load");
        assertThat(loads).hasSize(2);
        var loadBody = ServerJson.read(loads.get(1).body());
        assertThat(loadBody.path("conversationId").asText()).isEqualTo(conversationId);
        assertThat(loadBody.path("userId").asText()).isEqualTo("alice");
        assertThat(loadBody.path("question").asText()).isEqualTo("那线上呢？");
        assertThat(loadBody.path("totalMaxTokens").asInt()).isEqualTo(2000);
        assertThat(loads.get(1).header("api-key")).isEqualTo("integration-secret");
        assertThat(SERVER.requests("/context/append")).hasSize(4);

        messages("alice", conversationId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(4))
                .andExpect(jsonPath("$.messages[0].content")
                        .value("A 套餐在营业厅办理多少钱？"))
                .andExpect(jsonPath("$.messages[1].content")
                        .value("营业厅办理 A 套餐需要 30 GEL [1]。"))
                .andExpect(jsonPath("$.messages[2].content").value("那线上呢？"))
                .andExpect(jsonPath("$.messages[3].content")
                        .value("线上办理 A 套餐需要 25 GEL [1]。"));
        assertThat(ServerJson.read(loads.get(1).body()).toString()).doesNotContain("999");
    }

    @Test
    void externalFailureFallsBackToLocalContextAndDoesNotFailAnswer() throws Exception {
        seed("shop-a", "retail", "A", "shop", "营业厅办理 A 套餐当前资费 30 GEL");
        seed("online-a", "retail", "A", "online", "线上办理 A 套餐当前资费 25 GEL");
        rewriter.enqueue("A 套餐在营业厅办理多少钱？", "A 套餐在线上办理多少钱？");
        scriptModel(plan("A"), sufficient("e1"),
                answerJson("营业厅办理 A 套餐需要 30 GEL [e1]。", "e1"),
                plan("A"), sufficient("e1"),
                answerJson("线上办理 A 套餐需要 25 GEL [e1]。", "e1"));
        String conversationId = createConversation();
        answer("alice", answerBody("A 套餐在营业厅办理多少钱？", FULL_DIMS_A,
                conversationId, null))
                .andExpect(status().isOk());
        SERVER.fail("/context/load", 503);
        SERVER.fail("/context/append", 500);

        MvcResult second = answer("alice", answerBody("那线上呢？",
                "{\"channel\":\"online\"}", conversationId, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("ANSWER_READY"))
                .andExpect(jsonPath("$.answer").value("线上办理 A 套餐需要 25 GEL [1]。"))
                .andExpect(jsonPath("$.citations.length()").value(1))
                .andExpect(jsonPath("$.citations[0].chunkId").value("online-a"))
                .andReturn();
        String traceId = JsonPath.read(
                second.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.traceId");

        trace("alice", traceId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contextDegraded").value(true));
        ContextBundle secondContext = rewriter.invocations().get(1).context();
        assertThat(secondContext.degraded()).isTrue();
        assertThat(secondContext.degradedReason())
                .isEqualTo("external_provider_unavailable");
        assertThat(secondContext.items()).extracting(ContextItem::source)
                .doesNotContain(ContextSource.EXTERNAL);
        assertThat(secondContext.items()).extracting(ContextItem::text)
                .anyMatch(text -> text.contains("A 套餐在营业厅办理多少钱？"))
                .anyMatch(text -> text.contains("营业厅办理 A 套餐需要 30 GEL [1]。"));
        messages("alice", conversationId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(4))
                .andExpect(jsonPath("$.messages[3].content")
                        .value("线上办理 A 套餐需要 25 GEL [1]。"));
        assertThat(meterRegistry.find("rerag.context.provider.failures")
                .tag("provider", "external-provider").counter())
                .isNotNull()
                .satisfies(counter -> assertThat(counter.count()).isGreaterThanOrEqualTo(1.0));
    }

    private void seed(String chunkId, String space, String productCode, String channel,
                      String text) {
        Instant from = TestConfig.NOW.minusSeconds(86_400);
        Instant until = TestConfig.NOW.plusSeconds(86_400);
        EvidenceHit hit = new EvidenceHit(chunkId, 1, "catalog/" + productCode + "#" + chunkId,
                text, Map.of("product", productCode, "region", "GE", "channel", channel),
                from, until, TrustLevel.OFFICIAL);
        chunkIndexWriter.upsert(new IndexedChunk(hit, space));
    }

    private void scriptModel(String... contents) {
        Deque<String> responses = new ArrayDeque<>(List.of(contents));
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        when(chatModel.call(any(Prompt.class))).thenAnswer(invocation -> {
            String content = responses.pollFirst();
            if (content == null) {
                throw new AssertionError("Unexpected ChatModel call");
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
        });
    }

    private String createConversation() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/conversations")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(StandardCharsets.UTF_8),
                "$.conversationId");
    }

    private ResultActions answer(String userId, String body) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/answers")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (userId != null) {
            request.header("X-User-Id", userId);
        }
        return mockMvc.perform(request);
    }

    private ResultActions messages(String userId, String conversationId) throws Exception {
        return mockMvc.perform(get("/api/v1/conversations/{id}/messages", conversationId)
                .header("X-User-Id", userId));
    }

    private ResultActions trace(String userId, String traceId) throws Exception {
        return mockMvc.perform(get("/api/v1/traces/{traceId}", traceId)
                .header("X-User-Id", userId));
    }

    private static String answerBody(String question, String dimensionsJson,
                                     String conversationId, String requestId) {
        StringBuilder body = new StringBuilder("{\"question\":\"").append(question).append('"');
        if (dimensionsJson != null) {
            body.append(",\"dimensions\":").append(dimensionsJson);
        }
        if (conversationId != null) {
            body.append(",\"conversationId\":\"").append(conversationId).append('"');
        }
        if (requestId != null) {
            body.append(",\"requestId\":\"").append(requestId).append('"');
        }
        return body.append('}').toString();
    }

    private static String plan(String productCode) {
        return """
                {"subQuestions":[{"id":"sq-1","text":"营业厅当前价格",
                "searchQuestion":"营业厅当前生效资费","productCode":"%s"}]}
                """.formatted(productCode);
    }

    private static String sufficient(String... evidenceRefs) {
        return "{\"verdict\":\"SUFFICIENT\",\"evidenceIds\":" + jsonArray(evidenceRefs) + "}";
    }

    private static String answerJson(String text, String... evidenceRefs) {
        return "{\"answer\":\"" + text + "\",\"evidenceIds\":" + jsonArray(evidenceRefs) + "}";
    }

    private static String jsonArray(String... values) {
        return Arrays.stream(values)
                .map(value -> "\"" + value + "\"")
                .collect(Collectors.joining(",", "[", "]"));
    }

    record Invocation(String question, ContextBundle context) {
    }

    static class ScriptedQueryRewriter implements QueryRewriter {

        private final Deque<RewrittenQuery> responses = new ArrayDeque<>();
        private final List<Invocation> invocations = new ArrayList<>();

        void enqueue(String... questions) {
            for (String question : questions) {
                responses.addLast(new RewrittenQuery(question, "scripted", false));
            }
        }

        void reset() {
            responses.clear();
            invocations.clear();
        }

        List<Invocation> invocations() {
            return List.copyOf(invocations);
        }

        @Override
        public RewrittenQuery rewrite(String question, ContextBundle context) {
            invocations.add(new Invocation(question, context));
            RewrittenQuery next = responses.pollFirst();
            return next == null ? new RewrittenQuery(question, "scripted", false) : next;
        }
    }

    @TestConfiguration
    static class TestConfig {

        static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

        @Bean
        ScriptedQueryRewriter scriptedQueryRewriter() {
            return new ScriptedQueryRewriter();
        }

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    static final class ServerJson {

        private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
                new com.fasterxml.jackson.databind.ObjectMapper();

        private ServerJson() {
        }

        static com.fasterxml.jackson.databind.JsonNode read(String body) {
            try {
                return MAPPER.readTree(body);
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
        }
    }

    static final class ContextFakeServer implements AutoCloseable {

        record RecordedRequest(String method, String path, Map<String, String> headers,
                               String body) {

            String header(String name) {
                return headers.get(name.toLowerCase(java.util.Locale.ROOT));
            }
        }

        private final HttpServer server;
        private final java.util.concurrent.ExecutorService executor =
                Executors.newCachedThreadPool();
        private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
        private final AtomicReference<Response> load = new AtomicReference<>(
                new Response(200, "{\"items\":[{\"id\":\"ext-1\",\"role\":\"USER\","
                        + "\"text\":\"" + EXTERNAL_TEXT + "\",\"tokenEstimate\":10}]}"));
        private final AtomicReference<Response> recall = new AtomicReference<>(
                new Response(200, "{\"items\":[]}"));
        private final AtomicReference<Response> append = new AtomicReference<>(
                new Response(200, "{}"));
        private final AtomicInteger compactCalls = new AtomicInteger();

        private record Response(int status, String body) {
        }

        private ContextFakeServer(HttpServer server) {
            this.server = server;
        }

        static ContextFakeServer start() {
            try {
                HttpServer httpServer = HttpServer.create(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
                ContextFakeServer fake = new ContextFakeServer(httpServer);
                httpServer.setExecutor(fake.executor);
                httpServer.createContext("/", fake::handle);
                httpServer.start();
                return fake;
            } catch (IOException failure) {
                throw new IllegalStateException("fake context server could not start", failure);
            }
        }

        void reset() {
            requests.clear();
            load.set(new Response(200, "{\"items\":[{\"id\":\"ext-1\",\"role\":\"USER\","
                    + "\"text\":\"" + EXTERNAL_TEXT + "\",\"tokenEstimate\":10}]}"));
            recall.set(new Response(200, "{\"items\":[]}"));
            append.set(new Response(200, "{}"));
            compactCalls.set(0);
        }

        void fail(String path, int status) {
            Response failure = new Response(status, "{\"error\":\"down\"}");
            if ("/context/load".equals(path)) {
                load.set(failure);
            } else if ("/context/append".equals(path)) {
                append.set(failure);
            } else if ("/context/recall".equals(path)) {
                recall.set(failure);
            }
        }

        List<RecordedRequest> requests(String path) {
            return requests.stream().filter(request -> request.path().equals(path)).toList();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            Map<String, String> headers = new java.util.TreeMap<>();
            exchange.getRequestHeaders().forEach((key, values) -> {
                if (!values.isEmpty()) {
                    headers.put(key.toLowerCase(java.util.Locale.ROOT), values.get(0));
                }
            });
            String body = new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8);
            requests.add(new RecordedRequest(exchange.getRequestMethod(), path, headers, body));
            Response response = switch (path) {
                case "/context/load" -> load.get();
                case "/context/recall" -> recall.get();
                case "/context/append" -> append.get();
                case "/context/compact" -> {
                    compactCalls.incrementAndGet();
                    yield new Response(404, "{\"error\":\"not found\"}");
                }
                default -> new Response(404, "{\"error\":\"not found\"}");
            };
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
