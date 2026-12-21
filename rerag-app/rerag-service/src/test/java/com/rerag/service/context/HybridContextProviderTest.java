package com.rerag.service.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.InMemoryConversationStore;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HybridContextProviderTest extends ContextProviderContract {

    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String DEFAULT_LOAD = """
            {"items":[{"id":"ext-1","source":"EXTERNAL","role":"USER",
                       "text":"外部补充上下文","tokenEstimate":10}]}
            """;

    private FakeContextHttpServer server;
    private InMemoryConversationStore store;
    private CharBasedTokenEstimator estimator;
    private ContextProperties properties;
    private RecordingMetrics metrics;
    private HybridContextProvider provider;

    @BeforeEach
    void setUp() throws Exception {
        server = FakeContextHttpServer.start();
        server.respond("/context/load", 200, DEFAULT_LOAD);
        server.respond("/context/append", 200, "{}");
        server.respond("/context/compact", 404, "{}");
        store = new InMemoryConversationStore();
        estimator = new CharBasedTokenEstimator();
        metrics = new RecordingMetrics();
        properties = new ContextProperties(true, "hybrid", 3, 60, 40, 20, 80, false, 3, 20,
                true, false, new ContextProperties.External(server.url(), "secret-key",
                Duration.ofSeconds(2), Duration.ofSeconds(5)));
        provider = fixture(store, properties, metrics).hybrid();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private Fixture fixture(InMemoryConversationStore targetStore, ContextProperties props,
                            ContextMetrics targetMetrics) {
        return fixture(targetStore, props, targetMetrics, null);
    }

    private Fixture fixture(InMemoryConversationStore targetStore, ContextProperties props,
                            ContextMetrics targetMetrics, ContextRetriever retriever) {
        ContextAssembler assembler = new ContextAssembler(estimator, props);
        ContextManager manager = new ContextManager(targetStore, retriever,
                new SlidingWindowCompressor(estimator), assembler, estimator, props);
        LocalContextProvider local = new LocalContextProvider(targetStore, manager);
        ExternalContextHttpClient client = new ExternalContextHttpClient(props.external());
        ExternalContextProvider external = new ExternalContextProvider(local, client,
                assembler, estimator, targetMetrics, CLOCK);
        HybridContextProvider hybrid = new HybridContextProvider(local, external, assembler,
                targetMetrics);
        return new Fixture(local, external, hybrid);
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
        provider.appendTurn(turn(conversation, 0L,
                "测".repeat(20), "测".repeat(20), "测".repeat(20)));
    }

    @Test
    void mergesLocalAndExternalWithLocalPriorityAndDeduplication() {
        Conversation conversation = store.create("alice", null, NOW);
        AppendTurnResult appended = provider.appendTurn(turn(conversation, 0L,
                "本地问题一", "本地回答一"));
        String localMessageId = appended.messages().get(0).messageId();
        server.respond("/context/load", 200, """
                {"items":[
                  {"id":"%s","role":"USER","text":"外部冲突文本","tokenEstimate":5},
                  {"id":"ext-1","role":"USER","text":"外部补充上下文","tokenEstimate":10}
                ]}
                """.formatted(localMessageId));

        ContextProviderResult result = provider.load(new LoadContextRequest(
                conversation.conversationId(), "alice", "追问", 80, null));

        ContextBundle bundle = result.bundle();
        assertThat(bundle.degraded()).isFalse();
        assertThat(bundle.strategy()).isEqualTo("recent+external");
        assertThat(bundle.items()).anySatisfy(item -> {
            assertThat(item.id()).isEqualTo(localMessageId);
            assertThat(item.source()).isEqualTo(ContextSource.RECENT);
            assertThat(item.text()).isEqualTo("本地问题一");
        });
        assertThat(bundle.items()).anySatisfy(item -> {
            assertThat(item.source()).isEqualTo(ContextSource.EXTERNAL);
            assertThat(item.text()).isEqualTo("外部补充上下文");
        });
        assertThat(bundle.items()).noneMatch(item -> item.text().contains("外部冲突文本"));
        assertThat(metrics.failures()).isEmpty();
    }

    @Test
    void externalFailureDegradesToLocalContextAndRecordsMetric() {
        Conversation conversation = store.create("alice", null, NOW);
        provider.appendTurn(turn(conversation, 0L, "本地保留问题", "本地保留回答"));
        server.respond("/context/load", 500, "{\"error\":\"down\"}");

        ContextProviderResult result = provider.load(new LoadContextRequest(
                conversation.conversationId(), "alice", "追问", 80, null));

        ContextBundle bundle = result.bundle();
        assertThat(bundle.degraded()).isTrue();
        assertThat(bundle.degradedReason())
                .isEqualTo(HybridContextProvider.DEGRADED_PROVIDER_UNAVAILABLE);
        assertThat(bundle.items()).extracting(ContextItem::source)
                .doesNotContain(ContextSource.EXTERNAL);
        assertThat(bundle.items()).extracting(ContextItem::text)
                .contains("本地保留问题", "本地保留回答");
        assertThat(metrics.failures()).containsExactly(HybridContextProvider.METRIC_PROVIDER);
    }

    @Test
    void externalMalformedResponseAlsoDegrades() {
        Conversation conversation = store.create("alice", null, NOW);
        provider.appendTurn(turn(conversation, 0L, "本地问题", "本地回答"));
        server.respond("/context/load", 200, "{\"items\":\"bad\"}");

        ContextProviderResult result = provider.load(new LoadContextRequest(
                conversation.conversationId(), "alice", "追问", 80, null));

        assertThat(result.bundle().degraded()).isTrue();
        assertThat(result.bundle().degradedReason())
                .isEqualTo(HybridContextProvider.DEGRADED_PROVIDER_UNAVAILABLE);
        assertThat(result.bundle().items()).extracting(ContextItem::text)
                .contains("本地问题", "本地回答");
        assertThat(metrics.failures()).contains(HybridContextProvider.METRIC_PROVIDER);
    }

    @Test
    void externalFailureReportsExternalReasonEvenWhenAutoRetrieverRecallAlsoFailed() {
        server.respond("/context/recall", 503, "{\"error\":\"recall down\"}");
        server.respond("/context/load", 503, "{\"error\":\"load down\"}");
        ContextProperties down = new ContextProperties(true, "hybrid", 3, 60, 40, 20, 80,
                true, 3, 20, true, false, new ContextProperties.External(server.url(),
                        "secret-key", Duration.ofSeconds(2), Duration.ofSeconds(5)),
                true, "local", "auto");
        ExternalContextHttpClient client = new ExternalContextHttpClient(down.external());
        ContextRetriever retriever = new ThirdPartyMemoryRetriever(client, estimator, metrics,
                CLOCK);
        Fixture fixture = fixture(store, down, metrics, retriever);
        Conversation conversation = store.create("alice", null, NOW);
        fixture.hybrid().appendTurn(turn(conversation, 0L, "本地保留问题", "本地保留回答"));

        ContextProviderResult result = fixture.hybrid().load(new LoadContextRequest(
                conversation.conversationId(), "alice", "订单 X9", 80, null));

        assertThat(result.bundle().degraded()).isTrue();
        assertThat(result.bundle().degradedReason())
                .isEqualTo(HybridContextProvider.DEGRADED_PROVIDER_UNAVAILABLE);
        assertThat(result.recallAttempted()).isTrue();
        assertThat(result.recallFailed()).isTrue();
        assertThat(result.bundle().items()).extracting(ContextItem::text)
                .contains("本地保留问题", "本地保留回答");
        assertThat(metrics.failures())
                .contains(ThirdPartyMemoryRetriever.METRIC_PROVIDER,
                        HybridContextProvider.METRIC_PROVIDER);
    }

    @Test
    void appendTurnAlwaysWritesLocalAndExternalFailureDoesNotBlock() {
        Conversation conversation = store.create("alice", null, NOW);
        server.respond("/context/append", 503, "{\"error\":\"down\"}");

        AppendTurnResult result = provider.appendTurn(turn(conversation, 0L,
                "混合问题", "混合回答"));

        assertThat(result.messages()).extracting(ConversationMessage::seq)
                .containsExactly(1L, 2L);
        assertThat(store.listMessages(conversation.conversationId(), 0L, 10))
                .extracting(ConversationMessage::content)
                .containsExactly("混合问题", "混合回答");
        assertThat(server.requests("/context/append")).hasSize(2);
        assertThat(metrics.failures()).contains(ExternalContextProvider.METRIC_APPEND);
    }

    @Test
    void compactDelegatesToLocalCompactionWithoutCallingExternalCompact() {
        Conversation conversation = store.create("alice", null, NOW);
        Conversation updated = provider.appendTurn(turn(conversation, 0L,
                "消息一", "消息二", "消息三", "消息四")).conversation();

        ContextCompactionOutcome outcome = provider.compactWithOutcome(
                new CompactRequest(updated, NOW.plusSeconds(5)));

        assertThat(outcome.triggered()).isTrue();
        assertThat(outcome.attempted()).isTrue();
        assertThat(outcome.failed()).isFalse();
        assertThat(provider.compact(new CompactRequest(updated, NOW))).isEmpty();
        assertThat(server.requests("/context/compact")).isEmpty();
    }

    private record Fixture(LocalContextProvider local, ExternalContextProvider external,
                           HybridContextProvider hybrid) {
    }

    static final class RecordingMetrics implements ContextMetrics {

        private final List<String> failures = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public void providerFailure(String provider) {
            failures.add(provider);
        }

        List<String> failures() {
            return List.copyOf(failures);
        }
    }
}
