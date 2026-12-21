package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rerag.service.cache.InMemoryAnswerCache;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.config.AnswerCacheProperties;
import com.rerag.service.config.KnowledgeSpaceProperties;
import com.rerag.service.config.KnowledgeSpaceProperties.SpaceDefinition;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.context.CharBasedTokenEstimator;
import com.rerag.service.context.ContextAssembler;
import com.rerag.service.context.ContextBundle;
import com.rerag.service.context.ContextCompressor;
import com.rerag.service.context.ContextItem;
import com.rerag.service.context.ContextManager;
import com.rerag.service.context.ContextProperties;
import com.rerag.service.context.ContextRetriever;
import com.rerag.service.context.ContextSource;
import com.rerag.service.context.QueryRewriter;
import com.rerag.service.context.RewrittenQuery;
import com.rerag.service.conversation.AppendTurnCommand;
import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationIdempotencyConflictException;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationMessageDraft;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.ConversationSummary;
import com.rerag.service.conversation.ConversationVersionConflictException;
import com.rerag.service.conversation.InMemoryConversationStore;
import com.rerag.service.observ.AnswerTrace;
import com.rerag.service.observ.InMemoryTraceStore;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.reasoning.Assessment;
import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.reasoning.ReasoningOutcome;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.ReasoningResult;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.RetrievalUnavailableException;
import com.rerag.service.retrieval.TrustLevel;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AnswerServiceConversationTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final AnswerCacheProperties CACHE_PROPERTIES =
            new AnswerCacheProperties(Duration.ofHours(1), "pipeline-v1");
    private static final CharBasedTokenEstimator ESTIMATOR = new CharBasedTokenEstimator();
    private static final EvidenceHit HIT = new EvidenceHit("chunk-1", 1, "anchor#1", "30 GEL",
            Map.of("city", "Tbilisi", "employeeLevel", "gold"),
            NOW.minusSeconds(3600), NOW.plusSeconds(3600), TrustLevel.OFFICIAL);

    private final ReasoningGraph graph = mock(ReasoningGraph.class);
    private final InMemoryKnowledgeEpoch epoch = new InMemoryKnowledgeEpoch();
    private final InMemoryAnswerCache cache = new InMemoryAnswerCache(100, epoch, CLOCK);
    private final InMemoryConversationStore conversationStore = new InMemoryConversationStore();
    private final InMemoryTraceStore traceStore = new InMemoryTraceStore(100);
    private final ScriptedRewriter rewriter = new ScriptedRewriter();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AtomicReference<Set<String>> grants = new AtomicReference<>(
            Set.of("travel", "retail"));
    private final UserGrantResolver resolver = userId -> "bob".equals(userId)
            ? Optional.of(Set.of("private")) : Optional.of(grants.get());
    private final KnowledgeSpaceSchemaRegistry registrySchema =
            KnowledgeSpaceSchemaRegistry.fromProperties(new KnowledgeSpaceProperties(Map.of(
                    "travel", new SpaceDefinition(
                            List.of("city", "employeeLevel", "expenseType"),
                            List.of("city", "employeeLevel")),
                    "retail", new SpaceDefinition(
                            List.of("product", "region", "channel"),
                            List.of("product", "region", "channel")))));

    @BeforeEach
    void setUp() {
        when(graph.run(any(ReasoningRequest.class))).thenReturn(answerReady());
    }

    private AnswerService service(ContextProperties properties, QueryRewriter queryRewriter) {
        AnswerRequestMapper mapper = new AnswerRequestMapper(CLOCK, registrySchema);
        ContextManager contextManager = new ContextManager(conversationStore, null, null,
                new ContextAssembler(ESTIMATOR, properties), ESTIMATOR, properties);
        return new AnswerService(graph, resolver, mapper, new AnswerResponseMapper(), cache,
                epoch, traceStore, new AnswerMetrics(registry), CLOCK, CACHE_PROPERTIES,
                conversationStore, queryRewriter, contextManager, properties, ESTIMATOR);
    }

    private AnswerService service(ContextProperties properties) {
        return service(properties, rewriter);
    }

    private static ContextProperties properties(int recentMessages, int recentTokens,
                                                boolean cacheDegraded) {
        return new ContextProperties(true, "local", recentMessages, recentTokens, 1500, 400,
                2000, false, 3, 300, true, cacheDegraded, null);
    }

    private Conversation conversation(String userId) {
        return conversationStore.create(userId, null, NOW);
    }

    private static AnswerRequest request(String question, Map<String, String> dimensions,
                                         String conversationId, String requestId) {
        return new AnswerRequest(question, dimensions, null, conversationId, requestId);
    }

    private static Map<String, String> travelDims() {
        return Map.of("city", "Tbilisi", "employeeLevel", "gold");
    }

    @Test
    void validatesRequestDimensionsAndInheritsThenMergesOverConversationValues() {
        AnswerService service = service(properties(6, 1200, false));
        Conversation conversation = conversation("alice");
        rewriter.enqueue("Tbilisi 餐费多少？", "那餐费标准呢？", "换个城市餐费多少？");

        service.answer("alice", request("Tbilisi 餐费多少？", travelDims(),
                conversation.conversationId(), null));
        Conversation afterFirst = conversationStore.findById(conversation.conversationId())
                .orElseThrow();
        assertThat(afterFirst.lastDimensions()).containsEntry("city", "Tbilisi")
                .containsEntry("employeeLevel", "gold");
        assertThat(afterFirst.lastSeq()).isEqualTo(2L);

        service.answer("alice", request("那餐费标准呢？", null,
                conversation.conversationId(), null));
        service.answer("alice", request("换个城市餐费多少？", Map.of("city", "Batumi"),
                conversation.conversationId(), null));

        ArgumentCaptor<ReasoningRequest> requests = ArgumentCaptor.forClass(ReasoningRequest.class);
        verify(graph, times(3)).run(requests.capture());
        assertThat(requests.getAllValues().get(1).scope().dimensions())
                .containsEntry("city", "Tbilisi").containsEntry("employeeLevel", "gold");
        assertThat(requests.getAllValues().get(2).scope().dimensions())
                .containsEntry("city", "Batumi").containsEntry("employeeLevel", "gold");
        assertThat(requests.getAllValues().get(1).question()).isEqualTo("那餐费标准呢？");
        Conversation afterThird = conversationStore.findById(conversation.conversationId())
                .orElseThrow();
        assertThat(afterThird.lastDimensions()).containsEntry("city", "Batumi")
                .containsEntry("employeeLevel", "gold");
        assertThat(rewriter.invocations()).hasSize(3);
        assertThat(rewriter.invocations().get(1).context().items()).isNotEmpty();
    }

    @Test
    void authorizationShrinkMakesInheritedDimensionsInvalidWith400AndWritesNothing() {
        AnswerService service = service(properties(6, 1200, false));
        Conversation conversation = conversation("alice");
        rewriter.enqueue("Tbilisi 餐费多少？", "那餐费标准呢？");

        service.answer("alice", request("Tbilisi 餐费多少？", travelDims(),
                conversation.conversationId(), null));
        grants.set(Set.of("retail"));

        assertThatThrownBy(() -> service.answer("alice", request("那餐费标准呢？", null,
                conversation.conversationId(), null)))
                .isInstanceOf(InvalidRequestFieldException.class)
                .satisfies(failure -> assertThat(((InvalidRequestFieldException) failure)
                        .getField()).isEqualTo("dimensions"));

        verify(graph, times(1)).run(any(ReasoningRequest.class));
        Conversation unchanged = conversationStore.findById(conversation.conversationId())
                .orElseThrow();
        assertThat(unchanged.lastSeq()).isEqualTo(2L);
        assertThat(conversationStore.listMessages(conversation.conversationId(), 0, 10))
                .hasSize(2);
    }

    @Test
    void conversationCacheSeparatesByConversationIdAndRewrittenQuestion() {
        ContextProperties props = properties(1, 1, false);
        rewriter.enqueue("rewritten one", "rewritten one", "rewritten two");
        AnswerService service = service(props);
        Conversation first = conversation("alice");
        Conversation second = conversation("alice");

        service.answer("alice", request("原问题", travelDims(),
                first.conversationId(), null));
        service.answer("alice", request("原问题", travelDims(),
                second.conversationId(), null));
        service.answer("alice", request("原问题", travelDims(),
                first.conversationId(), null));

        verify(graph, times(3)).run(any(ReasoningRequest.class));
        assertThat(cache.size()).isEqualTo(3);
    }

    @Test
    void changedContextFingerprintMissesEvenWhenRewrittenQuestionAndDimensionsMatch() {
        rewriter.enqueue("standalone question", "standalone question");
        AnswerService service = service(properties(2, 1200, false));
        Conversation conversation = conversation("alice");

        AnswerResponse first = service.answer("alice", request("follow up one",
                travelDims(), conversation.conversationId(), null));
        AnswerResponse second = service.answer("alice", request("follow up two",
                travelDims(), conversation.conversationId(), null));

        assertThat(first.cached()).isFalse();
        assertThat(second.cached()).isFalse();
        verify(graph, times(2)).run(any(ReasoningRequest.class));
        assertThat(cache.size()).isEqualTo(2);
    }

    @Test
    void degradedRewriteIsNotCachedByDefaultAndIsCachedWhenConfigured() {
        rewriter.enqueueDegraded("原问题", "原问题");
        AnswerService service = service(properties(1, 1, false));
        Conversation conversation = conversation("alice");
        String id = conversation.conversationId();

        service.answer("alice", request("原问题", travelDims(), id, null));
        service.answer("alice", request("原问题", travelDims(), id, null));

        verify(graph, times(2)).run(any(ReasoningRequest.class));
        assertThat(cache.size()).isZero();
        assertThat(counter("rerag.context.rewrite.failures")).isEqualTo(2.0);

        InMemoryAnswerCache degradedCache = new InMemoryAnswerCache(100, epoch, CLOCK);
        InMemoryKnowledgeEpoch degradedEpoch = new InMemoryKnowledgeEpoch();
        ReasoningGraph degradedGraph = mock(ReasoningGraph.class);
        when(degradedGraph.run(any(ReasoningRequest.class))).thenReturn(answerReady());
        ScriptedRewriter degradedRewriter = new ScriptedRewriter();
        degradedRewriter.enqueueDegraded("原问题", "原问题");
        ContextProperties degradedProps = properties(1, 1, true);
        AnswerService degradedService = new AnswerService(degradedGraph, resolver,
                new AnswerRequestMapper(CLOCK, registrySchema), new AnswerResponseMapper(),
                degradedCache, degradedEpoch, null, AnswerMetrics.disabled(), CLOCK,
                CACHE_PROPERTIES, conversationStore, degradedRewriter,
                new ContextManager(conversationStore, null, null,
                        new ContextAssembler(ESTIMATOR, degradedProps), ESTIMATOR, degradedProps),
                degradedProps, ESTIMATOR);
        service = degradedService;

        service.answer("alice", request("原问题", travelDims(), id, null));
        service.answer("alice", request("原问题", travelDims(), id, null));

        verify(degradedGraph, times(1)).run(any(ReasoningRequest.class));
        assertThat(degradedCache.size()).isEqualTo(1);
    }

    @Test
    void cacheHitStillAppendsAssistantMessageAndWritesTrace() {
        AnswerService service = service(properties(1, 1, false));
        Conversation conversation = conversation("alice");
        String id = conversation.conversationId();
        Map<String, String> dims = travelDims();

        AnswerResponse first = service.answer("alice", request("原问题", dims, id, null));
        AnswerResponse second = service.answer("alice", request("原问题", dims, id, null));

        assertThat(first.cached()).isFalse();
        assertThat(second.cached()).isTrue();
        assertThat(second.rounds()).isZero();
        assertThat(second.conversationId()).isEqualTo(id);
        assertThat(second.messageId()).isNotBlank().isNotEqualTo(first.messageId());
        verify(graph, times(1)).run(any(ReasoningRequest.class));
        assertThat(conversationStore.listMessages(id, 0, 10)).hasSize(4);
        assertThat(traceStore.size()).isEqualTo(2);
        AnswerTrace secondTrace = traceStore.find(second.traceId()).orElseThrow();
        assertThat(secondTrace.cached()).isTrue();
        assertThat(secondTrace.conversationId()).isEqualTo(id);
        assertThat(secondTrace.messageId()).isEqualTo(second.messageId());
        assertThat(secondTrace.turnSeq()).isEqualTo(4L);
    }

    @Test
    void failedGraphRunWritesNoPartialTurnOrDimensions() {
        when(graph.run(any(ReasoningRequest.class)))
                .thenThrow(new RetrievalUnavailableException("backend down",
                        new IllegalStateException("root")));
        AnswerService service = service(properties(6, 1200, false));
        Conversation conversation = conversation("alice");

        assertThatThrownBy(() -> service.answer("alice", request("Tbilisi 餐费多少？",
                travelDims(), conversation.conversationId(), null)))
                .isInstanceOf(RetrievalUnavailableException.class);

        Conversation unchanged = conversationStore.findById(conversation.conversationId())
                .orElseThrow();
        assertThat(unchanged.lastSeq()).isZero();
        assertThat(unchanged.version()).isZero();
        assertThat(unchanged.lastDimensions()).isEmpty();
        assertThat(conversationStore.listMessages(conversation.conversationId(), 0, 10))
                .isEmpty();
        assertThat(traceStore.size()).isZero();
    }

    @Test
    void recallProviderFailureIsCountedAndDoesNotBlockTheAnswer() {
        ContextProperties props = new ContextProperties(true, "local", 6, 1200, 1500, 400,
                2000, true, 3, 300, true, false, null);
        ContextRetriever failing = recallRequest -> {
            throw new IllegalStateException("recall down");
        };
        ContextManager manager = new ContextManager(conversationStore, failing, null,
                new ContextAssembler(ESTIMATOR, props), ESTIMATOR, props);
        AnswerService service = new AnswerService(graph, resolver,
                new AnswerRequestMapper(CLOCK, registrySchema), new AnswerResponseMapper(), cache,
                epoch, traceStore, new AnswerMetrics(registry), CLOCK, CACHE_PROPERTIES,
                conversationStore, rewriter, manager, props, ESTIMATOR);
        Conversation conversation = conversation("alice");
        Conversation prepared = conversationStore.appendTurn(new AppendTurnCommand(
                conversation.conversationId(), "alice", conversation.version(),
                List.of(new ConversationMessageDraft(ConversationMessageRole.USER, "历史消息",
                        travelDims(), NOW, null, null, null, null, null, 4)),
                conversation.lastDimensions(), NOW.plusSeconds(1))).conversation();

        AnswerResponse response = service.answer("alice", request("Tbilisi 餐费多少？",
                travelDims(), prepared.conversationId(), null));

        assertThat(response.outcome()).isEqualTo("ANSWER_READY");
        assertThat(counter("rerag.context.provider.failures", "provider", "local-recall"))
                .isEqualTo(1.0);
        assertThat(registry.get("rerag.context.load.duration").timer().count()).isEqualTo(1);
        assertThat(registry.get("rerag.context.tokens").tag("source", "recent").counter())
                .isNotNull();
    }

    @Test
    void contextMetricsRecordRecallHitsAndSummaryRunsAndFailures() {
        ContextProperties props = new ContextProperties(true, "local", 1, 1200, 1500, 400,
                2000, true, 3, 300, true, false, null);
        ContextRetriever retriever = recallRequest -> List.of(new ContextItem("old-message",
                ContextSource.RECALLED, 0L, "USER", "旧消息", 3, 60, "local", NOW));
        ContextCompressor failingCompressor = request -> {
            throw new IllegalStateException("summary down");
        };
        ContextManager manager = new ContextManager(conversationStore, retriever,
                failingCompressor, new ContextAssembler(ESTIMATOR, props), ESTIMATOR, props);
        AnswerService service = new AnswerService(graph, resolver,
                new AnswerRequestMapper(CLOCK, registrySchema), new AnswerResponseMapper(), cache,
                epoch, traceStore, new AnswerMetrics(registry), CLOCK, CACHE_PROPERTIES,
                conversationStore, rewriter, manager, props, ESTIMATOR);
        Conversation conversation = conversation("alice");

        AnswerResponse response = service.answer("alice", request("Tbilisi 餐费多少？",
                travelDims(), conversation.conversationId(), null));

        assertThat(response.outcome()).isEqualTo("ANSWER_READY");
        assertThat(counter("rerag.context.recall.hits")).isEqualTo(1.0);
        assertThat(counter("rerag.context.summary.runs")).isEqualTo(1.0);
        assertThat(counter("rerag.context.summary.failures")).isEqualTo(1.0);
        assertThat(registry.get("rerag.context.tokens").tag("source", "recalled").counter()
                .count()).isEqualTo(3.0);
        assertThat(traceStore.find(response.traceId()).orElseThrow().recalledSeqs())
                .containsExactly(0L);
    }

    @Test
    void singleTurnFlowRemainsUnchangedAndOmitsConversationFields() {
        AnswerService service = service(properties(6, 1200, false));

        AnswerResponse response = service.answer("alice",
                request("Tbilisi 餐费多少？", travelDims(), null, null));

        assertThat(response.outcome()).isEqualTo("ANSWER_READY");
        assertThat(response.conversationId()).isNull();
        assertThat(response.messageId()).isNull();
        assertThat(response.rewrittenQuestion()).isNull();
        assertThat(rewriter.invocations()).isEmpty();
        AnswerTrace trace = traceStore.find(response.traceId()).orElseThrow();
        assertThat(trace.conversationId()).isNull();
        assertThat(trace.contextStrategy()).isNull();
    }


    @Test
    void duplicateRequestIdWithSamePayloadReplaysAndDifferentPayloadConflicts() {
        AnswerService service = service(properties(6, 1200, false));
        Conversation conversation = conversation("alice");
        String id = conversation.conversationId();
        rewriter.enqueue("改写问题");

        AnswerResponse first = service.answer("alice",
                request("原问题", travelDims(), id, "req-1"));
        AnswerResponse replay = service.answer("alice",
                request("原问题", travelDims(), id, "req-1"));

        assertThat(replay.messageId()).isEqualTo(first.messageId());
        assertThat(replay.traceId()).isEqualTo(first.traceId());
        assertThat(replay.answer()).isEqualTo(first.answer());
        assertThat(replay.cached()).isTrue();
        assertThat(replay.rewrittenQuestion()).isEqualTo("改写问题");
        verify(graph, times(1)).run(any(ReasoningRequest.class));
        assertThat(rewriter.invocations()).hasSize(1);

        assertThatThrownBy(() -> service.answer("alice",
                request("另一个问题", travelDims(), id, "req-1")))
                .isInstanceOf(RequestIdConflictException.class);
        assertThatThrownBy(() -> service.answer("alice",
                request("原问题", Map.of("city", "Batumi", "employeeLevel", "gold"), id,
                        "req-1")))
                .isInstanceOf(RequestIdConflictException.class);
        verify(graph, times(1)).run(any(ReasoningRequest.class));
    }

    @Test
    void duplicateRequestIdStillValidatesQuestionAndDimensionsBeforeReplay() {
        AnswerService service = service(properties(6, 1200, false));
        Conversation conversation = conversation("alice");
        String id = conversation.conversationId();
        rewriter.enqueue("改写问题");
        service.answer("alice", request("原问题", travelDims(), id, "req-1"));

        assertThatThrownBy(() -> service.answer("alice",
                request("   ", travelDims(), id, "req-1")))
                .isInstanceOf(InvalidRequestFieldException.class)
                .satisfies(failure -> assertThat(((InvalidRequestFieldException) failure)
                        .getField()).isEqualTo("question"));
        assertThatThrownBy(() -> service.answer("alice",
                request("原\u0000问题", travelDims(), id, "req-1")))
                .isInstanceOf(InvalidRequestFieldException.class)
                .satisfies(failure -> assertThat(((InvalidRequestFieldException) failure)
                        .getField()).isEqualTo("question"));
        assertThatThrownBy(() -> service.answer("alice",
                request("原问题", Map.of("city", "Tbilisi", "unexpected", "x"), id, "req-1")))
                .isInstanceOf(InvalidRequestFieldException.class)
                .satisfies(failure -> assertThat(((InvalidRequestFieldException) failure)
                        .getField()).isEqualTo("dimensions"));
        assertThat(conversationStore.listMessages(id, 0, 10)).hasSize(2);
    }

    @Test
    void replaySucceedsWhenTraceLookupFails() {
        Conversation conversation = conversation("alice");
        String id = conversation.conversationId();
        TraceStore failingFind = mock(TraceStore.class);
        when(failingFind.find(any())).thenThrow(new IllegalStateException("trace down"));
        AnswerService service = service(properties(6, 1200, false), rewriter,
                conversationStore, failingFind);
        rewriter.enqueue("改写问题");

        AnswerResponse first = service.answer("alice",
                request("原问题", travelDims(), id, "req-trace"));
        AnswerResponse replay = service.answer("alice",
                request("原问题", travelDims(), id, "req-trace"));

        assertThat(replay.messageId()).isEqualTo(first.messageId());
        assertThat(replay.answer()).isEqualTo(first.answer());
        assertThat(replay.rewrittenQuestion()).isNull();
        assertThat(replay.cached()).isTrue();
    }

    @Test
    void appendVersionConflictDoesNotWriteTheAnswerCache() {
        Conversation conversation = conversation("alice");
        String id = conversation.conversationId();
        AnswerService service = service(properties(1, 1, false));
        rewriter.enqueue("改写问题");
        when(graph.run(any(ReasoningRequest.class))).thenAnswer(invocation -> {
            Conversation current = conversationStore.findById(id).orElseThrow();
            conversationStore.appendTurn(new AppendTurnCommand(id, "alice", current.version(),
                    List.of(new ConversationMessageDraft(ConversationMessageRole.USER,
                            "并发消息", travelDims(), NOW, null, null, null, null, null, 3)),
                    travelDims(), NOW.plusSeconds(1)));
            return answerReady();
        });

        assertThatThrownBy(() -> service.answer("alice",
                request("原问题", travelDims(), id, null)))
                .isInstanceOf(ConversationVersionConflictException.class);

        assertThat(cache.size()).isZero();
        assertThat(conversationStore.listMessages(id, 0, 10)).hasSize(1);
    }

    @Test
    void concurrentDuplicateRequestIdRaceReplaysCompletedTurnWithoutCaching() {
        DelegatingConversationStore racingStore =
                new DelegatingConversationStore(conversationStore);
        Conversation conversation = racingStore.create("alice", null, NOW);
        String id = conversation.conversationId();
        ContextProperties props = properties(6, 1200, false);
        ContextManager manager = new ContextManager(racingStore, null, null,
                new ContextAssembler(ESTIMATOR, props), ESTIMATOR, props);
        AnswerService service = new AnswerService(graph, resolver,
                new AnswerRequestMapper(CLOCK, registrySchema), new AnswerResponseMapper(), cache,
                epoch, traceStore, new AnswerMetrics(registry), CLOCK, CACHE_PROPERTIES,
                racingStore, rewriter, manager, props, ESTIMATOR);
        rewriter.enqueue("改写问题");
        racingStore.armRaceOnNextRequestedTurn();

        AnswerResponse response = service.answer("alice",
                request("原问题", travelDims(), id, "race-1"));

        assertThat(response.messageId()).isNotBlank();
        assertThat(response.cached()).isTrue();
        assertThat(response.answer()).isEqualTo("价格是 30 GEL [1]。");
        assertThat(cache.size()).isZero();
        verify(graph, times(1)).run(any(ReasoningRequest.class));
        assertThat(racingStore.listMessages(id, 0, 10)).hasSize(2);
    }

    @Test
    void disabledContextTreatsConversationRequestsAsSingleTurn() {
        ContextProperties disabled = new ContextProperties(false, "local", 6, 1200, 1500, 400,
                2000, false, 3, 300, true, false, null);
        AnswerService service = service(disabled);
        Conversation conversation = conversation("alice");
        String id = conversation.conversationId();

        AnswerResponse response = service.answer("alice",
                request("原问题", travelDims(), id, "req-disabled"));

        assertThat(response.outcome()).isEqualTo("ANSWER_READY");
        assertThat(response.conversationId()).isNull();
        assertThat(response.messageId()).isNull();
        assertThat(response.rewrittenQuestion()).isNull();
        assertThat(rewriter.invocations()).isEmpty();
        assertThat(conversationStore.listMessages(id, 0, 10)).isEmpty();
        AnswerTrace trace = traceStore.find(response.traceId()).orElseThrow();
        assertThat(trace.conversationId()).isNull();
        assertThat(trace.contextStrategy()).isNull();
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void unsafeRewrittenQuestionsFallBackToTheOriginalQuestion() {
        AnswerService service = service(properties(6, 1200, false));
        String[] badRewrites = {"坏\u0000问题", "\u0001控制符"};
        for (String bad : badRewrites) {
            Conversation conversation = conversation("alice");
            rewriter.enqueue(bad);
            AnswerResponse response = service.answer("alice",
                    request("原问题", travelDims(), conversation.conversationId(), null));

            assertThat(response.rewrittenQuestion()).isEqualTo("原问题");
            AnswerTrace trace = traceStore.find(response.traceId()).orElseThrow();
            assertThat(trace.rewriteDegraded()).isTrue();
        }
        verify(graph, times(2)).run(any(ReasoningRequest.class));
    }

    @Test
    void assistantContentWithNulOrControlCharsIsSanitizedBeforePersistence() {
        when(graph.run(any(ReasoningRequest.class))).thenReturn(new ReasoningResult(
                ReasoningOutcome.ANSWER_READY, null, null, 1, List.of(),
                List.of(new Assessment.Sufficient(List.of(HIT))), List.of(HIT),
                "价格\u0000是 30 GEL\u0001 [e1]。", null, false, null));
        AnswerService service = service(properties(6, 1200, false));
        Conversation conversation = conversation("alice");

        AnswerResponse response = service.answer("alice",
                request("原问题", travelDims(), conversation.conversationId(), null));

        assertThat(response.outcome()).isEqualTo("ANSWER_READY");
        ConversationMessage assistant = conversationStore
                .listMessages(conversation.conversationId(), 0, 10).get(1);
        assertThat(assistant.content()).doesNotContain("\u0000", "\u0001")
                .contains("价格");
    }

    @Test
    void recallFailureDegradesContextSkipsCacheAndIsRecordedInTrace() {
        ContextProperties props = new ContextProperties(true, "local", 6, 1200, 1500, 400,
                2000, true, 3, 300, true, false, null);
        ContextRetriever failing = recallRequest -> {
            throw new IllegalStateException("recall down");
        };
        ContextManager manager = new ContextManager(conversationStore, failing, null,
                new ContextAssembler(ESTIMATOR, props), ESTIMATOR, props);
        AnswerService service = new AnswerService(graph, resolver,
                new AnswerRequestMapper(CLOCK, registrySchema), new AnswerResponseMapper(), cache,
                epoch, traceStore, new AnswerMetrics(registry), CLOCK, CACHE_PROPERTIES,
                conversationStore, rewriter, manager, props, ESTIMATOR);
        Conversation conversation = conversation("alice");

        AnswerResponse response = service.answer("alice",
                request("原问题", travelDims(), conversation.conversationId(), null));

        assertThat(response.outcome()).isEqualTo("ANSWER_READY");
        assertThat(cache.size()).isZero();
        AnswerTrace trace = traceStore.find(response.traceId()).orElseThrow();
        assertThat(trace.contextDegraded()).isTrue();
        assertThat(trace.rewriteDegraded()).isFalse();
        assertThat(counter("rerag.context.provider.failures", "provider", "local-recall"))
                .isEqualTo(1.0);
    }

    @Test
    void rewrittenQuestionIsRedactedSanitizedAndConfigurable() {
        AnswerService service = service(properties(6, 1200, false));
        Conversation conversation = conversation("alice");
        rewriter.enqueue("A 套餐 13800138000 多少钱");

        AnswerResponse response = service.answer("alice",
                request("原问题", travelDims(), conversation.conversationId(), null));

        assertThat(response.rewrittenQuestion()).doesNotContain("13800138000")
                .contains("[手机号]");
        AnswerTrace trace = traceStore.find(response.traceId()).orElseThrow();
        assertThat(trace.rewrittenQuestion()).doesNotContain("13800138000")
                .contains("[手机号]");

        ContextProperties hidden = new ContextProperties(true, "local", 6, 1200, 1500, 400,
                2000, false, 3, 300, true, false, null, false);
        ScriptedRewriter hiddenRewriter = new ScriptedRewriter();
        hiddenRewriter.enqueue("A 套餐 13800138000 多少钱");
        AnswerService hiddenService = service(hidden, hiddenRewriter);
        Conversation hiddenConversation = conversation("alice");

        AnswerResponse hiddenResponse = hiddenService.answer("alice",
                request("原问题", travelDims(), hiddenConversation.conversationId(), null));

        assertThat(hiddenResponse.rewrittenQuestion()).isNull();
        AnswerTrace hiddenTrace = traceStore.find(hiddenResponse.traceId()).orElseThrow();
        assertThat(hiddenTrace.rewrittenQuestion()).isNotBlank()
                .doesNotContain("13800138000");
    }

    private AnswerService service(ContextProperties properties, QueryRewriter queryRewriter,
                                  ConversationStore store, TraceStore traces) {
        AnswerRequestMapper mapper = new AnswerRequestMapper(CLOCK, registrySchema);
        ContextManager contextManager = new ContextManager(store, null, null,
                new ContextAssembler(ESTIMATOR, properties), ESTIMATOR, properties);
        return new AnswerService(graph, resolver, mapper, new AnswerResponseMapper(), cache,
                epoch, traces, new AnswerMetrics(registry), CLOCK, CACHE_PROPERTIES, store,
                queryRewriter, contextManager, properties, ESTIMATOR);
    }

    private double counter(String name, String... tags) {
        io.micrometer.core.instrument.search.Search search = registry.find(name);
        for (int index = 0; index + 1 < tags.length; index += 2) {
            search = search.tag(tags[index], tags[index + 1]);
        }
        Counter counter = search.counter();
        return counter == null ? 0 : counter.count();
    }

    private static ReasoningResult answerReady() {
        return new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, 1, List.of(),
                List.of(new Assessment.Sufficient(List.of(HIT))), List.of(HIT),
                "价格是 30 GEL [e1]。", null, false, null);
    }

    record Invocation(String question, ContextBundle context) {
    }

    static class ScriptedRewriter implements QueryRewriter {

        private final Deque<RewrittenQuery> responses = new ArrayDeque<>();
        private final List<Invocation> invocations = new ArrayList<>();

        void enqueue(String... questions) {
            for (String question : questions) {
                responses.addLast(new RewrittenQuery(question, "scripted", false));
            }
        }

        void enqueueDegraded(String... questions) {
            for (String question : questions) {
                responses.addLast(new RewrittenQuery(question, "fallback", true));
            }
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

    static final class DelegatingConversationStore implements ConversationStore {

        private final ConversationStore delegate;
        private boolean raceOnNextRequestedTurn;

        DelegatingConversationStore(ConversationStore delegate) {
            this.delegate = delegate;
        }

        void armRaceOnNextRequestedTurn() {
            raceOnNextRequestedTurn = true;
        }

        @Override
        public Conversation create(String userId, String title, Instant now) {
            return delegate.create(userId, title, now);
        }

        @Override
        public Optional<Conversation> findById(String conversationId) {
            return delegate.findById(conversationId);
        }

        @Override
        public Optional<Conversation> findByIdAndOwner(String conversationId, String userId) {
            return delegate.findByIdAndOwner(conversationId, userId);
        }

        @Override
        public AppendTurnResult appendTurn(AppendTurnCommand command) {
            boolean hasRequestId = command.messages().stream()
                    .anyMatch(message -> message.requestId() != null);
            if (raceOnNextRequestedTurn && hasRequestId) {
                raceOnNextRequestedTurn = false;
                delegate.appendTurn(command);
                throw new ConversationIdempotencyConflictException("simulated race");
            }
            return delegate.appendTurn(command);
        }

        @Override
        public java.util.List<ConversationMessage> listMessages(String conversationId,
                                                                long afterSeq, int limit) {
            return delegate.listMessages(conversationId, afterSeq, limit);
        }

        @Override
        public java.util.List<ConversationMessage> listRecentMessages(String conversationId,
                                                                      long afterSeq, int limit) {
            return delegate.listRecentMessages(conversationId, afterSeq, limit);
        }

        @Override
        public Optional<ConversationMessage> findByIdempotent(String conversationId,
                                                              String requestId) {
            return delegate.findByIdempotent(conversationId, requestId);
        }

        @Override
        public java.util.List<ConversationMessage> searchMessages(String conversationId,
                                                                  String userId, String query,
                                                                  int limit) {
            return delegate.searchMessages(conversationId, userId, query, limit);
        }

        @Override
        public Optional<ConversationSummary> getSummary(String conversationId) {
            return delegate.getSummary(conversationId);
        }

        @Override
        public void saveSummary(ConversationSummary summary) {
            delegate.saveSummary(summary);
        }

        @Override
        public Conversation archive(String conversationId, String userId, Instant now) {
            return delegate.archive(conversationId, userId, now);
        }
    }
}
