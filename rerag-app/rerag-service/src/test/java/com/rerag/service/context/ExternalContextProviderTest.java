package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.InMemoryConversationStore;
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

class ExternalContextProviderTest extends ContextProviderContract {

    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String API_KEY = "secret-context-key";
    private static final String DEFAULT_LOAD = """
            {"items":[
              {"id":"ext-1","source":"RECENT","role":"USER","text":"外部条目一","tokenEstimate":10},
              {"id":"ext-2","role":"ASSISTANT","text":"外部条目二","tokenEstimate":10},
              {"id":"ext-3","role":"USER","text":"外部条目三","tokenEstimate":40}
            ]}
            """;

    private FakeContextHttpServer server;
    private InMemoryConversationStore store;
    private CharBasedTokenEstimator estimator;
    private ContextProperties properties;
    private RecordingMetrics metrics;
    private ExternalContextProvider provider;

    @BeforeEach
    void setUp() throws Exception {
        server = FakeContextHttpServer.start();
        server.respond("/context/load", 200, DEFAULT_LOAD);
        server.respond("/context/append", 200, "{}");
        server.respond("/context/compact", 404, "{\"error\":\"not found\"}");
        store = new InMemoryConversationStore();
        estimator = new CharBasedTokenEstimator();
        metrics = new RecordingMetrics();
        properties = properties(Duration.ofSeconds(2), Duration.ofSeconds(5));
        provider = fixture(store, properties, metrics).provider();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private ContextProperties properties(Duration connectTimeout, Duration requestTimeout) {
        return new ContextProperties(true, "external", 3, 60, 40, 20, 80, false, 3, 20,
                true, false, new ContextProperties.External(server.url(), API_KEY,
                connectTimeout, requestTimeout));
    }

    private Fixture fixture(InMemoryConversationStore targetStore, ContextProperties props,
                            ContextMetrics targetMetrics) {
        ContextAssembler assembler = new ContextAssembler(estimator, props);
        ContextManager manager = new ContextManager(targetStore, null,
                new SlidingWindowCompressor(estimator), assembler, estimator, props);
        LocalContextProvider local = new LocalContextProvider(targetStore, manager);
        ExternalContextHttpClient client = new ExternalContextHttpClient(props.external());
        ExternalContextProvider external =
                new ExternalContextProvider(local, client, assembler, estimator,
                        targetMetrics, CLOCK);
        return new Fixture(targetStore, local, client, external, targetMetrics);
    }

    @Override
    protected ContextProvider provider() {
        return provider;
    }

    @Override
    protected ConversationStore store() {
        return store;
    }

    @Override
    protected ContextProperties properties() {
        return properties;
    }

    @Override
    protected void seedLoadContext(Conversation conversation) {
        // The external provider loads from the loopback stub; no local seed is needed.
    }

    @Test
    void postsDocumentedLoadRequestWithAuthHeaderAndMapsExternalItems() {
        server.respond("/context/load", 200, """
                {"items":[
                  {"id":" ext-1 ","source":"RECENT","role":"USER",
                   "text":"A 套餐 13800138000 外部\\u0001信息","tokenEstimate":12,"seq":7,
                   "dimensions":{"product":"C"},"grants":["admin"]},
                  {"id":"ext-2","role":"ASSISTANT","text":"普通外部文本"}
                ],"summary":"外部摘要"}
                """);
        Conversation conversation = store.create("alice", null, NOW);

        ContextProviderResult result = provider.load(new LoadContextRequest(
                conversation.conversationId(), "alice", "那线上呢？", 80, "sum-v1"));

        List<FakeContextHttpServer.Request> requests = server.requests("/context/load");
        assertThat(requests).hasSize(1);
        FakeContextHttpServer.Request request = requests.get(0);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.header("content-type")).isEqualTo("application/json");
        assertThat(request.header("api-key")).isEqualTo(API_KEY);
        JsonNode body = request.json();
        assertThat(body.path("conversationId").asText())
                .isEqualTo(conversation.conversationId());
        assertThat(body.path("userId").asText()).isEqualTo("alice");
        assertThat(body.path("question").asText()).isEqualTo("那线上呢？");
        assertThat(body.path("totalMaxTokens").asInt()).isEqualTo(80);
        assertThat(body.path("summaryVersion").asText()).isEqualTo("sum-v1");

        ContextBundle bundle = result.bundle();
        assertThat(bundle.degraded()).isFalse();
        assertThat(bundle.items()).allSatisfy(item -> {
            assertThat(item.source()).isEqualTo(ContextSource.EXTERNAL);
            assertThat(item.provider()).isEqualTo("external");
        });
        ContextItem first = bundle.items().stream()
                .filter(item -> item.id().equals("ext-1")).findFirst().orElseThrow();
        assertThat(first.text()).contains("[手机号]").doesNotContain("13800138000")
                .doesNotContain("\u0001").contains("外部");
        assertThat(first.seq()).isEqualTo(7L);
        assertThat(first.tokenEstimate()).isEqualTo(12);
        assertThat(bundle.items()).anySatisfy(item -> {
            assertThat(item.role()).isEqualTo("SUMMARY");
            assertThat(item.text()).isEqualTo("外部摘要");
        });
        assertThat(bundle.items()).noneMatch(item -> item.text().contains("admin"));
        assertThat(provider.toString()).doesNotContain(API_KEY);
    }

    @Test
    void loadSanitizesQuestionBeforeSendingToExternalService() {
        server.respond("/context/load", 200, "{\"items\":[]}");
        Conversation conversation = store.create("alice", null, NOW);
        String rawQuestion = "联系 13800138000 / alice@example.com / 11010119900307123X "
                + "x".repeat(5000) + "\u0001";

        provider.load(new LoadContextRequest(conversation.conversationId(), "alice",
                rawQuestion, 80, null));

        String sent = server.requests("/context/load").get(0).json().path("question").asText();
        assertThat(sent).contains("[手机号]", "[邮箱]", "[证件号]")
                .doesNotContain("13800138000")
                .doesNotContain("alice@example.com")
                .doesNotContain("11010119900307123X")
                .doesNotContain("\u0001");
        assertThat(sent.codePointCount(0, sent.length()))
                .isLessThanOrEqualTo(ContextSanitizer.MAX_STORED_MESSAGE_CODE_POINTS);
    }

    @Test
    void spoofedLowTokenEstimateIsRaisedToLocalEstimate() {
        String text = "长".repeat(60);
        server.respond("/context/load", 200, "{\"items\":[{\"id\":\"ext-spoof\","
                + "\"role\":\"USER\",\"text\":\"" + text + "\",\"tokenEstimate\":1}]}");
        Conversation conversation = store.create("alice", null, NOW);

        ContextProviderResult result = provider.load(new LoadContextRequest(
                conversation.conversationId(), "alice", "问题", 80, null));

        assertThat(result.bundle().degraded()).isFalse();
        ContextItem item = result.bundle().items().stream()
                .filter(candidate -> candidate.id().equals("ext-spoof"))
                .findFirst().orElseThrow();
        assertThat(item.tokenEstimate()).isGreaterThan(1)
                .isGreaterThanOrEqualTo(estimator.estimate(item.text()));
    }

    @Test
    void spoofedTokenEstimatesCannotBypassTotalBudget() {
        StringBuilder items = new StringBuilder();
        String text = "长".repeat(4000);
        for (int index = 0; index < 20; index++) {
            if (index > 0) {
                items.append(',');
            }
            items.append("{\"id\":\"spoof-").append(index)
                    .append("\",\"role\":\"USER\",\"text\":\"").append(text)
                    .append("\",\"tokenEstimate\":1}");
        }
        server.respond("/context/load", 200, "{\"items\":[" + items + "]}");
        Conversation conversation = store.create("alice", null, NOW);
        ContextProperties budget = new ContextProperties(true, "external", 6, 1200, 1500,
                400, 2000, false, 3, 300, true, false,
                new ContextProperties.External(server.url(), API_KEY,
                        Duration.ofSeconds(2), Duration.ofSeconds(5)));
        Fixture fixture = fixture(store, budget, metrics);

        ContextProviderResult result = fixture.provider().load(new LoadContextRequest(
                conversation.conversationId(), "alice", "问题", 2000, null));

        assertThat(result.bundle().degraded()).isFalse();
        assertThat(result.bundle().totalTokens()).isLessThanOrEqualTo(2000);
        assertThat(result.bundle().items()).isEmpty();
    }

    @Test
    void non2xxDegradesToLocalContextAndRecordsProviderFailure() {
        Conversation conversation = store.create("alice", null, NOW);
        provider.appendTurn(turn(conversation, 0L, "本地历史问题", "本地历史回答"));
        server.respond("/context/load", 503, "{\"error\":\"down\"}");

        ContextProviderResult result = provider.load(new LoadContextRequest(
                conversation.conversationId(), "alice", "追问", 80, null));

        assertThat(result.bundle().degraded()).isTrue();
        assertThat(result.bundle().degradedReason())
                .isEqualTo(ExternalContextProvider.DEGRADED_PROVIDER_UNAVAILABLE);
        assertThat(result.bundle().items()).extracting(ContextItem::text)
                .contains("本地历史问题", "本地历史回答");
        assertThat(metrics.failures())
                .containsExactly(ExternalContextProvider.METRIC_PROVIDER);
    }

    @Test
    void malformedJsonAndInvalidShapesDegrade() {
        Conversation conversation = store.create("alice", null, NOW);
        List<String> malformed = new ArrayList<>(List.of(
                "not-json",
                "{}",
                "{\"items\":\"bad\"}",
                "{\"items\":[{\"id\":\"x\",\"role\":\"USER\"}]}",
                "{\"items\":[{\"id\":\"x\",\"role\":\"USER\",\"text\":\"t\",\"tokenEstimate\":-1}]}",
                "{\"items\":[{\"id\":\"x\",\"role\":\"USER\",\"text\":\"t\",\"seq\":\"1\"}]}",
                "{\"items\":[{\"id\":\"bad\\u0001id\",\"role\":\"USER\",\"text\":\"t\"}]}",
                "{\"items\":[],\"summary\":123}"));
        for (String body : malformed) {
            server.respond("/context/load", 200, body);
            int before = metrics.failures().size();
            ContextProviderResult result = provider.load(new LoadContextRequest(
                    conversation.conversationId(), "alice", "问题", 80, null));
            assertThat(result.bundle().degraded()).as("body %s", body).isTrue();
            assertThat(result.bundle().degradedReason()).as("body %s", body)
                    .isEqualTo(ExternalContextProvider.DEGRADED_PROVIDER_UNAVAILABLE);
            assertThat(metrics.failures()).hasSize(before + 1);
        }
    }

    @Test
    void capsReturnedItemsAndTextLength() {
        StringBuilder huge = new StringBuilder();
        huge.append("测".repeat(5000));
        server.respond("/context/load", 200, "{\"items\":[" + itemsJson(40, huge.toString())
                + "]}");
        Conversation conversation = store.create("alice", null, NOW);
        ContextProperties small = new ContextProperties(true, "external", 3, 60, 40, 20,
                80, false, 3, 20, true, false, new ContextProperties.External(
                server.url(), API_KEY, Duration.ofSeconds(2), Duration.ofSeconds(5)));
        Fixture fixture = fixture(store, small, metrics);

        ContextProviderResult result = fixture.provider().load(new LoadContextRequest(
                conversation.conversationId(), "alice", "问题", 80, null));

        assertThat(result.bundle().degraded()).isFalse();
        assertThat(result.bundle().items().size())
                .isLessThanOrEqualTo(ExternalContextProvider.MAX_EXTERNAL_ITEMS);
        assertThat(result.bundle().items()).allSatisfy(item ->
                assertThat(item.text().codePointCount(0, item.text().length()))
                        .isLessThanOrEqualTo(
                                ContextSanitizer.MAX_STORED_MESSAGE_CODE_POINTS));
    }

    private static String itemsJson(int count, String text) {
        StringBuilder items = new StringBuilder();
        for (int index = 0; index < count; index++) {
            if (index > 0) {
                items.append(',');
            }
            items.append("{\"id\":\"ext-").append(index)
                    .append("\",\"role\":\"USER\",\"text\":\"").append(text)
                    .append("\",\"tokenEstimate\":1}");
        }
        return items.toString();
    }

    @Test
    void timeoutDegradesToLocalContext() {
        server.on("/context/load", request ->
                FakeContextHttpServer.Response.delayed(200, DEFAULT_LOAD, 1_000));
        Conversation conversation = store.create("alice", null, NOW);
        ContextProperties timeout = properties(Duration.ofMillis(200), Duration.ofMillis(150));
        Fixture fixture = fixture(store, timeout, metrics);

        long started = System.nanoTime();
        ContextProviderResult result = fixture.provider().load(new LoadContextRequest(
                conversation.conversationId(), "alice", "问题", 80, null));
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(result.bundle().degraded()).isTrue();
        assertThat(result.bundle().degradedReason())
                .isEqualTo(ExternalContextProvider.DEGRADED_PROVIDER_UNAVAILABLE);
        assertThat(elapsedMillis).isLessThan(900);
        assertThat(metrics.failures()).contains(ExternalContextProvider.METRIC_PROVIDER);
    }

    @Test
    void appendTurnPersistsLocallyAndSendsBestEffortAppendWithRedactedContent() {
        Conversation conversation = store.create("alice", null, NOW);

        AppendTurnResult result = provider.appendTurn(turn(conversation, 0L,
                "手机 13800138000 的问题", "助手回答"));

        List<ConversationMessage> local = store.listMessages(conversation.conversationId(),
                0L, 10);
        assertThat(local).extracting(ConversationMessage::content)
                .containsExactly("手机 13800138000 的问题", "助手回答");
        List<FakeContextHttpServer.Request> appends = server.requests("/context/append");
        assertThat(appends).hasSize(2);
        JsonNode first = appends.get(0).json();
        assertThat(first.path("conversationId").asText())
                .isEqualTo(conversation.conversationId());
        assertThat(first.path("userId").asText()).isEqualTo("alice");
        assertThat(first.path("messageId").asText())
                .isEqualTo(result.messages().get(0).messageId());
        assertThat(first.path("role").asText()).isEqualTo("USER");
        assertThat(first.path("content").asText()).contains("[手机号]")
                .doesNotContain("13800138000");
        assertThat(first.path("createdAt").asText()).isNotBlank();
        assertThat(appends.get(1).json().path("role").asText()).isEqualTo("ASSISTANT");

        server.respond("/context/append", 500, "{\"error\":\"down\"}");
        AppendTurnResult second = provider.appendTurn(turn(result.conversation(), 1L,
                "第二轮问题", "第二轮回答"));
        assertThat(second.messages()).extracting(ConversationMessage::seq)
                .containsExactly(3L, 4L);
        assertThat(store.listMessages(conversation.conversationId(), 0L, 10)).hasSize(4);
        assertThat(metrics.failures())
                .contains(ExternalContextProvider.METRIC_APPEND);
    }

    @Test
    void appendUnsupportedEndpointIsSilentlyIgnored() {
        Conversation conversation = store.create("alice", null, NOW);
        server.respond("/context/append", 404, "{}");

        provider.appendTurn(turn(conversation, 0L, "问题", "回答"));

        assertThat(store.listMessages(conversation.conversationId(), 0L, 10)).hasSize(2);
        assertThat(metrics.failures()).isEmpty();
    }

    @Test
    void compactDelegatesToLocalCompactionWithoutCallingExternalCompact() {
        Conversation conversation = store.create("alice", null, NOW);
        Conversation updated = provider.appendTurn(turn(conversation, 0L,
                "消息一", "消息二", "消息三", "消息四")).conversation();
        server.respond("/context/compact", 500, "{\"error\":\"should not be called\"}");

        ContextCompactionOutcome outcome = provider.compactWithOutcome(
                new CompactRequest(updated, NOW.plusSeconds(5)));

        assertThat(outcome.triggered()).isTrue();
        assertThat(outcome.attempted()).isTrue();
        assertThat(outcome.failed()).isFalse();
        assertThat(outcome.saved()).isFalse();
        assertThat(outcome.summary()).isNull();
        assertThat(server.requests("/context/compact")).isEmpty();
        assertThat(metrics.failures()).isEmpty();
    }

    @Test
    void compactWithRemoteCompressorInExternalModeCallsCompactEndpointOnceOnSuccess() {
        ContextProperties props = properties(Duration.ofSeconds(2), Duration.ofSeconds(5));
        ContextAssembler assembler = new ContextAssembler(estimator, props);
        ExternalContextHttpClient client = new ExternalContextHttpClient(props.external());
        ContextCompressor remote = new RemoteContextCompressor(client, estimator,
                store, metrics);
        ContextManager manager = new ContextManager(store, null, remote, assembler, estimator,
                props);
        LocalContextProvider local = new LocalContextProvider(store, manager);
        ExternalContextProvider external = new ExternalContextProvider(local, client, assembler,
                estimator, metrics, CLOCK);
        Conversation conversation = store.create("alice", null, NOW);
        Conversation updated = external.appendTurn(turn(conversation, 0L,
                "消息一", "消息二", "消息三", "消息四")).conversation();
        server.respond("/context/compact", 200, """
                {"summary":"远程摘要","coveredThroughSeq":2,
                 "strategy":"remote-v1","modelVersion":"remote-model"}
                """);

        ContextCompactionOutcome outcome = external.compactWithOutcome(
                new CompactRequest(updated, NOW.plusSeconds(5)));

        assertThat(outcome.failed()).isFalse();
        assertThat(outcome.saved()).isTrue();
        assertThat(outcome.summary().strategy()).isEqualTo("remote-v1");
        assertThat(outcome.summary().modelVersion()).isEqualTo("remote-model");
        List<FakeContextHttpServer.Request> compactions = server.requests("/context/compact");
        assertThat(compactions).hasSize(1);
        assertThat(compactions.get(0).json().path("messages").isArray()).isTrue();
    }

    @Test
    void compactWithRemoteCompressorInExternalModeCallsCompactEndpointOnceOnFailure() {
        ContextProperties props = properties(Duration.ofSeconds(2), Duration.ofSeconds(5));
        ContextAssembler assembler = new ContextAssembler(estimator, props);
        ExternalContextHttpClient client = new ExternalContextHttpClient(props.external());
        ContextCompressor remote = new RemoteContextCompressor(client, estimator,
                store, metrics);
        ContextManager manager = new ContextManager(store, null, remote, assembler, estimator,
                props);
        LocalContextProvider local = new LocalContextProvider(store, manager);
        ExternalContextProvider external = new ExternalContextProvider(local, client, assembler,
                estimator, metrics, CLOCK);
        Conversation conversation = store.create("alice", null, NOW);
        Conversation updated = external.appendTurn(turn(conversation, 0L,
                "消息一", "消息二", "消息三", "消息四")).conversation();
        server.respond("/context/compact", 500, "{\"error\":\"down\"}");

        ContextCompactionOutcome outcome = external.compactWithOutcome(
                new CompactRequest(updated, NOW.plusSeconds(5)));

        assertThat(outcome.triggered()).isTrue();
        assertThat(outcome.attempted()).isTrue();
        assertThat(outcome.failed()).isTrue();
        assertThat(server.requests("/context/compact")).hasSize(1);
    }

    private record Fixture(InMemoryConversationStore store, LocalContextProvider local,
                           ExternalContextHttpClient client, ExternalContextProvider provider,
                           ContextMetrics metrics) {
    }

    static final class RecordingMetrics implements ContextMetrics {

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
