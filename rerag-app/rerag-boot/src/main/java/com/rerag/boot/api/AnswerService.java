package com.rerag.boot.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.CacheKey;
import com.rerag.service.cache.CachedAnswer;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.config.AnswerCacheProperties;
import com.rerag.service.context.CharBasedTokenEstimator;
import com.rerag.service.context.CompactRequest;
import com.rerag.service.context.ContextAssembler;
import com.rerag.service.context.ContextBundle;
import com.rerag.service.context.ContextCompactionOutcome;
import com.rerag.service.context.ContextHashing;
import com.rerag.service.context.ContextItem;
import com.rerag.service.context.ContextManager;
import com.rerag.service.context.ContextProperties;
import com.rerag.service.context.ContextProvider;
import com.rerag.service.context.ContextProviderResult;
import com.rerag.service.context.ContextSanitizer;
import com.rerag.service.context.ContextSource;
import com.rerag.service.context.LoadContextRequest;
import com.rerag.service.context.LocalContextProvider;
import com.rerag.service.context.PassthroughQueryRewriter;
import com.rerag.service.context.QueryRewriter;
import com.rerag.service.context.TurnRecord;
import com.rerag.service.context.RewrittenQuery;
import com.rerag.service.context.TokenEstimator;
import com.rerag.service.conversation.AppendTurnResult;
import com.rerag.service.conversation.Conversation;
import com.rerag.service.conversation.ConversationMessage;
import com.rerag.service.conversation.ConversationMessageDraft;
import com.rerag.service.conversation.ConversationIdempotencyConflictException;
import com.rerag.service.conversation.ConversationMessageRole;
import com.rerag.service.conversation.ConversationNotFoundException;
import com.rerag.service.conversation.ConversationStatus;
import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.observ.AnswerTrace;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.reasoning.ReasoningOutcome;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.ReasoningResult;
import com.rerag.service.reasoning.RequestScope;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Orchestrates one answer request: resolve grants from the server identity, map the validated
 * request into the reasoning scope, run the graph, and map its typed result back to the wire
 * envelope. The graph's operational failures propagate to the exception handler so they keep
 * their 503 semantics instead of becoming business refusals.
 *
 * <p>Without a {@code conversationId} the single-turn flow is unchanged: no conversation or
 * context storage is read or written and the existing single-turn cache key is used. With a
 * {@code conversationId} the request additionally checks conversation ownership, merges request
 * dimensions over the last validated conversation dimensions, assembles bounded context, rewrites
 * the question (fail-open), uses a conversation-scoped cache key, runs the same reasoning graph on
 * the standalone question, then atomically appends the user and assistant messages and writes
 * trace/metadata. History is only used for rewriting and is never passed to the graph as
 * evidence. A failed graph run writes no partial turn, keeping sequences consistent.
 *
 * <p>Every successful outcome gets a fresh trace id and one {@link AnswerTrace}, including cache
 * hits, refusals, escalations and degraded answers. The caller identity is stripped once at the
 * entry and the stripped value is used for grant resolution, the trace and owner comparison. Trace
 * capture is fail-open. Metrics are optional and fail-open ({@link AnswerMetrics#disabled()}).
 */
public final class AnswerService {

    private static final ObjectMapper CITATION_MAPPER = new ObjectMapper();
    private static final int MAX_STANDALONE_QUESTION_CODE_POINTS = 2_000;

    private final ReasoningGraph reasoningGraph;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ManagedPipeline managed;

    private ReasoningResult executeGraph(ReasoningRequest request, String traceId, String actor) {
        return managed == null ? reasoningGraph.run(request) : managed.answer(request, traceId, actor);
    }

    private String pipelineVersion() {
        return managed == null ? cacheProperties.pipelineVersion()
                : cacheProperties.pipelineVersion() + "/" + managed.variant();
    }
    private final UserGrantResolver userGrantResolver;
    private final AnswerRequestMapper requestMapper;
    private final AnswerResponseMapper responseMapper;
    private final AnswerCache answerCache;
    private final KnowledgeEpoch knowledgeEpoch;
    private final TraceStore traceStore;
    private final AnswerMetrics metrics;
    private final Clock clock;
    private final AnswerCacheProperties cacheProperties;
    private final ConversationStore conversationStore;
    private final QueryRewriter queryRewriter;
    private final ContextProvider contextProvider;
    private final ContextProperties contextProperties;
    private final TokenEstimator tokenEstimator;

    /** Compatibility constructor for single-turn wiring and existing tests. */
    public AnswerService(ReasoningGraph reasoningGraph, UserGrantResolver userGrantResolver,
                         AnswerRequestMapper requestMapper, AnswerResponseMapper responseMapper,
                         AnswerCache answerCache, KnowledgeEpoch knowledgeEpoch,
                         TraceStore traceStore, AnswerMetrics metrics, Clock clock,
                         AnswerCacheProperties cacheProperties) {
        this(reasoningGraph, userGrantResolver, requestMapper, responseMapper, answerCache,
                knowledgeEpoch, traceStore, metrics, clock, cacheProperties, null, null, null,
                null, null);
    }

    public AnswerService(ReasoningGraph reasoningGraph, UserGrantResolver userGrantResolver,
                         AnswerRequestMapper requestMapper, AnswerResponseMapper responseMapper,
                         AnswerCache answerCache, KnowledgeEpoch knowledgeEpoch,
                         TraceStore traceStore, AnswerMetrics metrics, Clock clock,
                         AnswerCacheProperties cacheProperties,
                         ConversationStore conversationStore, QueryRewriter queryRewriter,
                         ContextManager contextManager, ContextProperties contextProperties,
                         TokenEstimator tokenEstimator) {
        this(reasoningGraph, userGrantResolver, requestMapper, responseMapper, answerCache,
                knowledgeEpoch, traceStore, metrics, clock, cacheProperties, conversationStore,
                queryRewriter, contextManager, contextProperties, tokenEstimator, null);
    }

    public AnswerService(ReasoningGraph reasoningGraph, UserGrantResolver userGrantResolver,
                         AnswerRequestMapper requestMapper, AnswerResponseMapper responseMapper,
                         AnswerCache answerCache, KnowledgeEpoch knowledgeEpoch,
                         TraceStore traceStore, AnswerMetrics metrics, Clock clock,
                         AnswerCacheProperties cacheProperties,
                         ConversationStore conversationStore, QueryRewriter queryRewriter,
                         ContextManager contextManager, ContextProperties contextProperties,
                         TokenEstimator tokenEstimator, ContextProvider contextProvider) {
        this.reasoningGraph = Objects.requireNonNull(reasoningGraph, "reasoningGraph");
        this.userGrantResolver = Objects.requireNonNull(userGrantResolver, "userGrantResolver");
        this.requestMapper = Objects.requireNonNull(requestMapper, "requestMapper");
        this.responseMapper = Objects.requireNonNull(responseMapper, "responseMapper");
        this.answerCache = answerCache;
        this.knowledgeEpoch = knowledgeEpoch;
        this.traceStore = traceStore;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.cacheProperties = Objects.requireNonNull(cacheProperties, "cacheProperties");
        this.conversationStore = conversationStore;
        this.contextProperties = contextProperties == null
                ? ContextProperties.defaults() : contextProperties;
        this.tokenEstimator = tokenEstimator == null
                ? new CharBasedTokenEstimator() : tokenEstimator;
        this.queryRewriter = queryRewriter == null
                ? new PassthroughQueryRewriter() : queryRewriter;
        if (contextProvider != null) {
            this.contextProvider = contextProvider;
        } else if (conversationStore != null) {
            ContextManager effectiveManager = contextManager != null ? contextManager
                    : defaultContextManager(conversationStore);
            this.contextProvider = new LocalContextProvider(conversationStore, effectiveManager);
        } else {
            this.contextProvider = null;
        }
    }

    private ContextManager defaultContextManager(ConversationStore store) {
        if (store == null) {
            return null;
        }
        return new ContextManager(store, null, null,
                new ContextAssembler(tokenEstimator, contextProperties), tokenEstimator,
                contextProperties);
    }

    public AnswerResponse answer(String userId, AnswerRequest request) {
        long startedAtNanos = System.nanoTime();
        metrics.answerStarted();
        try {
            String identity = requireIdentity(userId);
            // Fail closed exactly like a missing identity: an empty grant set must not become a
            // valid empty scope that could still be answered or leak a different refusal reason.
            Set<String> grantedSpaces = userGrantResolver.resolve(identity)
                    .filter(spaces -> !spaces.isEmpty())
                    .orElseThrow(() -> new UserNotAuthorizedException(
                            "The request identity has no granted knowledge spaces"));
            if (hasConversation(request) && contextProperties.enabled()) {
                // The conversation rewriter can call a model before its cache lookup.
                return LiveTurn.compute(() -> answerInConversation(identity, grantedSpaces, request, startedAtNanos));
            }
            return answerSingleTurn(identity, grantedSpaces, request, startedAtNanos);
        } catch (UserNotAuthorizedException failure) {
            metrics.unauthorized();
            metrics.answerDuration(elapsedSince(startedAtNanos));
            throw failure;
        } catch (RuntimeException failure) {
            metrics.answerFailed();
            metrics.answerDuration(elapsedSince(startedAtNanos));
            throw failure;
        }
    }

    private static boolean hasConversation(AnswerRequest request) {
        return request.conversationId() != null && !request.conversationId().isBlank();
    }

    private AnswerResponse answerSingleTurn(String identity, Set<String> grantedSpaces,
                                            AnswerRequest request, long startedAtNanos) {
        String traceId = UUID.randomUUID().toString();
        ReasoningRequest reasoningRequest =
                requestMapper.toReasoningRequest(request, grantedSpaces);
        Optional<CacheKey> key = cacheKey(reasoningRequest, request.asOf());
        AnswerResponse response;
        try (var lookup = AnswerLookup.open(answerCache, key)) {
            if (lookup.hit().isPresent()) {
                response = responseMapper.toCachedResponse(lookup.hit().get(), traceId);
            } else {
                // Followers and verified single-turn hits do not occupy a generation slot.
                ReasoningResult result = LiveTurn.compute(() -> executeGraph(reasoningRequest, traceId, identity));
                response = responseMapper.toResponse(result, traceId);
                LiveTurn.beforeCommit();
                if (key.isPresent() && cacheable(result)) {
                    lookup.publish().accept(toCachedAnswer(response), cacheProperties.ttl());
                }
            }
        }
        Duration duration = elapsedSince(startedAtNanos);
        saveTrace(traceId, identity, reasoningRequest.scope().grantedSpaces(), reasoningRequest,
                response, duration);
        metrics.answerRecorded(response);
        metrics.answerDuration(duration);
        return response;
    }

    private AnswerResponse answerInConversation(String identity, Set<String> grantedSpaces,
                                                AnswerRequest request, long startedAtNanos) {
        if (conversationStore == null || contextProvider == null) {
            throw new IllegalStateException("Conversation store is not configured");
        }
        String traceId = UUID.randomUUID().toString();
        // Validate question syntax before loading the conversation or running any rewriter.
        AnswerRequestMapper.validateQuestionSyntax(request.question());
        String conversationId = normalizeOptionalId(request.conversationId(), "conversationId");
        String requestId = normalizeOptionalId(request.requestId(), "requestId");
        Conversation conversation = conversationStore.findByIdAndOwner(conversationId, identity)
                .filter(value -> value.status() == ConversationStatus.ACTIVE)
                .filter(value -> userGrantResolver.permitsHistory(identity, value.createdAt()))
                .orElseThrow(ConversationNotFoundException::new);
        // Ownership, question syntax and merged dimension validation all happen before idempotent
        // replay so a bad retry is rejected instead of returning an unrelated old answer.
        ReasoningRequest baseRequest = requestMapper.toReasoningRequest(request.question(),
                mergeDimensions(conversation.lastDimensions(), request.dimensions()),
                request.asOf(), grantedSpaces);
        String requestHash = requestHash(baseRequest, request.asOf(), managed == null ? "" : managed.replayVariant());
        if (requestId != null) {
            Optional<ConversationMessage> completed = conversationStore
                    .findByIdempotent(conversationId, requestId);
            if (completed.isPresent()) {
                if (!requestHash.equals(completed.get().requestHash())) {
                    throw new RequestIdConflictException();
                }
                return replayCompleted(traceId, conversationId, completed.get(), startedAtNanos);
            }
        }
        ContextProviderResult loaded = loadContext(conversation, com.rerag.boot.telecom.TicketTool.withoutReference(baseRequest.question()));
        boolean liveBusiness = managed != null && managed.liveBusiness(baseRequest.question());
        RewrittenQuery rewritten = liveBusiness ? new RewrittenQuery(baseRequest.question(),"business",false)
                : rewriteQuestion(baseRequest.question(), loaded.bundle());
        if (rewritten.degraded()) {
            metrics.contextRewriteFailure();
        }
        ReasoningRequest reasoningRequest =
                new ReasoningRequest(rewritten.standaloneQuestion(), baseRequest.scope());
        boolean contextDegraded = loaded.bundle().degraded();
        boolean rewriteDegraded = rewritten.degraded();
        boolean degradedRequest = contextDegraded || rewriteDegraded;
        boolean cachingAllowed = !liveBusiness && (managed==null || !managed.liveBusiness(reasoningRequest.question())) && (contextProperties.cacheDegradedResults() || !degradedRequest);
        Optional<CacheKey> cacheKey = cachingAllowed
                ? conversationCacheKey(reasoningRequest, conversationId,
                        loaded.bundle().contextFingerprint())
                : Optional.empty();
        String exposedRewrite = exposedRewrittenQuestion(rewritten.standaloneQuestion());
        if (cacheKey.isPresent()) {
            Optional<CachedAnswer> cached = answerCache.get(cacheKey.get());
            if (cached.isPresent()) {
                AnswerResponse base = responseMapper.toCachedResponse(cached.get(), traceId,
                        conversationId, null, exposedRewrite);
                return completeConversationTurn(identity, conversation, requestId, base,
                        baseRequest, rewritten, loaded.bundle(), traceId, contextDegraded,
                        rewriteDegraded, requestHash, null, null, startedAtNanos);
            }
        }
        ReasoningResult result = executeGraph(reasoningRequest, traceId, identity);
        AnswerResponse base = responseMapper.toResponse(result, traceId, conversationId, null,
                exposedRewrite);
        boolean storeInCache = cacheKey.isPresent() && cacheable(result)
                && (contextProperties.cacheDegradedResults() || !degradedRequest);
        return completeConversationTurn(identity, conversation, requestId, base, baseRequest,
                rewritten, loaded.bundle(), traceId, contextDegraded, rewriteDegraded,
                requestHash, storeInCache ? cacheKey.get() : null,
                storeInCache ? toCachedAnswer(base) : null, startedAtNanos);
    }

    private ContextProviderResult loadContext(Conversation conversation, String question) {
        long loadStarted = System.nanoTime();
        ContextProviderResult loaded = contextProvider.load(new LoadContextRequest(
                conversation.conversationId(), conversation.userId(), question,
                contextProperties.totalMaxTokens(), null));
        metrics.contextLoadDuration(Duration.ofNanos(
                Math.max(0, System.nanoTime() - loadStarted)));
        recordContextTokenMetrics(loaded.bundle());
        if (loaded.recallFailed()) {
            metrics.contextProviderFailure("local-recall");
        }
        metrics.contextRecallHits(loaded.recalledCount());
        return loaded;
    }

    private void recordContextTokenMetrics(ContextBundle bundle) {
        Map<ContextSource, Integer> tokensBySource = new EnumMap<>(ContextSource.class);
        for (ContextItem item : bundle.items()) {
            int tokens = item.tokenEstimate() > 0
                    ? item.tokenEstimate() : tokenEstimator.estimate(item.text());
            tokensBySource.merge(item.source(), tokens, Integer::sum);
        }
        tokensBySource.forEach((source, tokens) ->
                metrics.contextTokens(source.name().toLowerCase(Locale.ROOT), tokens));
    }

    private RewrittenQuery rewriteQuestion(String question, ContextBundle bundle) {
        if (!contextProperties.enabled() || !contextProperties.rewriteEnabled()) {
            return new RewrittenQuery(question, "passthrough", false);
        }
        try {
            RewrittenQuery rewritten = queryRewriter.rewrite(question, bundle);
            if (rewritten == null || rewritten.standaloneQuestion() == null
                    || rewritten.standaloneQuestion().isBlank()
                    || ContextSanitizer.hasControlCharacter(rewritten.standaloneQuestion())
                    || rewritten.standaloneQuestion().codePointCount(0,
                            rewritten.standaloneQuestion().length())
                    > MAX_STANDALONE_QUESTION_CODE_POINTS) {
                return fallbackRewrite(question);
            }
            return rewritten;
        } catch (RuntimeException failure) {
            return fallbackRewrite(question);
        }
    }

    private static RewrittenQuery fallbackRewrite(String question) {
        return new RewrittenQuery(question, "rewrite-fallback", true);
    }

    private AnswerResponse completeConversationTurn(String identity, Conversation conversation,
                                                    String requestId, AnswerResponse baseResponse,
                                                    ReasoningRequest baseRequest,
                                                    RewrittenQuery rewritten,
                                                    ContextBundle bundle, String traceId,
                                                    boolean contextDegraded,
                                                    boolean rewriteDegraded,
                                                    String requestHash, CacheKey cacheKeyToStore,
                                                    CachedAnswer cachedToStore,
                                                    long startedAtNanos) {
        String originalQuestion = baseRequest.question();
        RequestScope scope = baseRequest.scope();
        String userContent = ContextSanitizer.sanitizeMessage(com.rerag.boot.telecom.TicketTool.withoutReference(originalQuestion));
        String assistantContent = baseResponse.answer() == null ? ""
                : ContextSanitizer.sanitizeMessage(baseResponse.answer());
        ConversationMessageDraft userDraft = new ConversationMessageDraft(
                ConversationMessageRole.USER, userContent, scope.dimensions(), scope.asOf(),
                null, null, null, null, null, tokenEstimator.estimate(userContent));
        ConversationMessageDraft assistantDraft = new ConversationMessageDraft(
                ConversationMessageRole.ASSISTANT, assistantContent, scope.dimensions(),
                scope.asOf(), baseResponse.outcome(), baseResponse.refusalReason(),
                encodeCitations(baseResponse.citations()), traceId, requestId,
                tokenEstimator.estimate(assistantContent), requestHash);
        AppendTurnResult appended;
        try {
            LiveTurn.beforeCommit();
            appended = contextProvider.appendTurn(new TurnRecord(
                    conversation.conversationId(), identity, conversation.version(),
                    List.of(userDraft, assistantDraft), scope.dimensions(), clock.instant()));
        } catch (ConversationIdempotencyConflictException conflict) {
            if (requestId != null) {
                Optional<ConversationMessage> existing = conversationStore
                        .findByIdempotent(conversation.conversationId(), requestId);
                if (existing.isPresent() && requestHash.equals(existing.get().requestHash())) {
                    return replayCompleted(traceId, conversation.conversationId(), existing.get(),
                            startedAtNanos);
                }
            }
            throw conflict;
        }
        if (cacheKeyToStore != null && cachedToStore != null) {
            // Cache is written only after the atomic turn append succeeds.
            answerCache.put(cacheKeyToStore, cachedToStore, cacheProperties.ttl());
        }
        Conversation updatedConversation = appended.conversation();
        ConversationMessage assistantMessage = appended.messages()
                .get(appended.messages().size() - 1);
        AnswerResponse response = baseResponse.withConversation(conversation.conversationId(),
                assistantMessage.messageId(),
                exposedRewrittenQuestion(rewritten.standaloneQuestion()));
        Duration duration = elapsedSince(startedAtNanos);
        saveConversationTrace(traceId, identity, originalQuestion, scope, response, duration,
                conversation.conversationId(), assistantMessage.messageId(),
                assistantMessage.seq(), rewritten.standaloneQuestion(), bundle, contextDegraded,
                rewriteDegraded);
        metrics.answerRecorded(response);
        metrics.answerDuration(duration);
        compactAfterTurn(updatedConversation);
        return response;
    }

    private AnswerResponse replayCompleted(String traceId, String conversationId,
                                           ConversationMessage assistantMessage,
                                           long startedAtNanos) {
        if (managed != null) managed.noteReplay();
        String effectiveTraceId = assistantMessage.traceId() == null
                ? traceId : assistantMessage.traceId();
        String rewritten = null;
        if (traceStore != null) {
            try {
                rewritten = traceStore.find(effectiveTraceId)
                        .map(AnswerTrace::rewrittenQuestion).orElse(null);
            } catch (RuntimeException ignored) {
                // Trace lookup is fail-open on replay; the stored message is still authoritative.
                rewritten = null;
            }
        }
        String answer = assistantMessage.content() == null
                || assistantMessage.content().isBlank() ? null : assistantMessage.content();
        AnswerResponse response = new AnswerResponse(
                assistantMessage.outcome() == null ? "REFUSED" : assistantMessage.outcome(),
                answer,
                decodeCitations(assistantMessage.citationsJson()),
                assistantMessage.refusalReason(),
                null,
                false,
                null,
                0,
                true,
                effectiveTraceId,
                null,
                null,
                conversationId,
                assistantMessage.messageId(),
                exposedRewrittenQuestion(rewritten));
        metrics.answerRecorded(response);
        metrics.answerDuration(elapsedSince(startedAtNanos));
        return response;
    }

    private void compactAfterTurn(Conversation conversation) {
        try {
            ContextCompactionOutcome compaction = contextProvider.compactWithOutcome(
                    new CompactRequest(conversation, clock.instant()));
            if (compaction.attempted()) {
                metrics.contextSummaryRun();
                if (compaction.failed()) {
                    metrics.contextSummaryFailure();
                }
            }
        } catch (RuntimeException ignored) {
            // Compaction is an optimization; failure must never fail the answer.
            metrics.contextSummaryFailure();
        }
    }

    private Optional<CacheKey> cacheKey(ReasoningRequest request, String requestedAsOf) {
        if (managed!=null && managed.liveBusiness(request.question())) return Optional.empty();
        if (answerCache == null || knowledgeEpoch == null) {
            return Optional.empty();
        }
        // Explicit snapshots of the public course have no additional dimensions. Do not
        // broaden the rule to account data, open scopes, or an implicit wall-clock time.
        if (request.scope().dimensions().isEmpty()) {
            if (managed == null || requestedAsOf == null || requestedAsOf.isBlank()
                    || !request.scope().grantedSpaces().equals(Set.of("course"))) return Optional.empty();
            return Optional.of(new CacheKey(request.question(), List.of("course"), Map.of(),
                    request.scope().asOf(), knowledgeEpoch.current(), pipelineVersion()));
        }
        return CacheKey.from(request, knowledgeEpoch.current(),
                pipelineVersion());
    }

    private Optional<CacheKey> conversationCacheKey(ReasoningRequest request,
                                                    String conversationId,
                                                    String contextFingerprint) {
        if (answerCache == null || knowledgeEpoch == null) {
            return Optional.empty();
        }
        return CacheKey.fromConversation(request, conversationId, contextFingerprint,
                knowledgeEpoch.current(), pipelineVersion());
    }

    private String exposedRewrittenQuestion(String rewritten) {
        if (rewritten == null || !contextProperties.exposeRewrittenQuestion()) {
            return null;
        }
        return ContextSanitizer.redactAndTruncate(rewritten,
                ContextSanitizer.MAX_REWRITTEN_QUESTION_CODE_POINTS);
    }

    /**
     * Canonical request fingerprint for idempotent replay: normalized question, sorted validated
     * dimensions and the requested applicability time (an omitted asOf stays omitted so retries
     * are not broken by clock movement).
     */
    private static String requestHash(ReasoningRequest baseRequest, String requestedAsOf, String agentRef) {
        StringBuilder canonical = new StringBuilder();
        canonical.append("q=").append(CacheKey.normalizeQuestion(baseRequest.question()))
                .append('\u001f');
        baseRequest.scope().dimensions().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> canonical.append("d=").append(entry.getKey()).append('=')
                        .append(entry.getValue()).append('\u001f'));
        boolean hasAsOf = requestedAsOf != null && !requestedAsOf.isBlank();
        canonical.append("asOf=")
                .append(hasAsOf ? baseRequest.scope().asOf().toString() : "");
        if (!agentRef.isEmpty()) canonical.append('\u001f').append("agent=").append(agentRef);
        return ContextHashing.sha256Hex(canonical.toString());
    }

    private static Map<String, String> mergeDimensions(Map<String, String> inherited,
                                                       Map<String, String> requested) {
        if (requested == null || requested.isEmpty()) {
            return inherited == null ? Map.of() : inherited;
        }
        Map<String, String> merged = new LinkedHashMap<>();
        if (inherited != null) {
            merged.putAll(inherited);
        }
        merged.putAll(requested);
        return merged;
    }

    private static String normalizeOptionalId(String value, String field) {
        if (value == null) {
            return null;
        }
        if (value.indexOf('\0') >= 0) {
            throw new InvalidRequestFieldException(field, "must not contain NUL");
        }
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean cacheable(ReasoningResult result) {
        return result.outcome() == ReasoningOutcome.ANSWER_READY
                && !result.degraded()
                && result.answer() != null && !result.answer().isBlank()
                && !result.citations().isEmpty();
    }

    private CachedAnswer toCachedAnswer(AnswerResponse response) {
        List<CachedAnswer.Citation> citations = response.citations().stream()
                .map(citation -> new CachedAnswer.Citation(citation.chunkId(),
                        citation.documentVersion(), citation.sourceAnchor(), citation.text()))
                .toList();
        return new CachedAnswer(response.answer(), citations, clock.instant());
    }

    private static String encodeCitations(List<AnswerResponse.Citation> citations) {
        if (citations.isEmpty()) {
            return null;
        }
        List<AnswerResponse.Citation> sanitized = citations.stream()
                .map(citation -> new AnswerResponse.Citation(citation.chunkId(),
                        citation.documentVersion(), citation.sourceAnchor(),
                        ContextSanitizer.sanitizeMessage(citation.text())))
                .toList();
        try {
            return CITATION_MAPPER.writeValueAsString(sanitized);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Citations could not be encoded", failure);
        }
    }

    private static List<AnswerResponse.Citation> decodeCitations(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<AnswerResponse.Citation> decoded = CITATION_MAPPER.readValue(json,
                    new TypeReference<List<AnswerResponse.Citation>>() {
                    });
            return decoded == null ? List.of() : List.copyOf(decoded);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Citations could not be decoded", failure);
        }
    }

    /**
     * Snapshots a single-turn result for diagnostics. Deliberately fail-open: tracing must not
     * change the answer contract, so snapshot construction and storage failures are swallowed and
     * counted, never propagated.
     */
    private void saveTrace(String traceId, String userId, Set<String> grantedSpaces,
                           ReasoningRequest request, AnswerResponse response,
                           Duration duration) {
        if (traceStore == null) {
            return;
        }
        try {
            AnswerTrace trace = new AnswerTrace(traceId, userId, List.copyOf(grantedSpaces),
                    request.question(), request.scope().dimensions(), request.scope().asOf(),
                    response.outcome(), response.refusalReason(), response.degraded(),
                    response.rounds(), response.cached(), response.citations().size(),
                    duration.toMillis(), clock.instant());
            traceStore.save(trace);
        } catch (RuntimeException ignored) {
            metrics.traceSaveFailed();
        }
    }

    private void saveConversationTrace(String traceId, String identity, String originalQuestion,
                                       RequestScope scope, AnswerResponse response,
                                       Duration duration, String conversationId,
                                       String messageId, long turnSeq, String rewrittenQuestion,
                                       ContextBundle bundle, boolean contextDegraded,
                                       boolean rewriteDegraded) {
        if (traceStore == null) {
            return;
        }
        try {
            List<Long> recalledSeqs = bundle.items().stream()
                    .filter(item -> item.source() == ContextSource.RECALLED)
                    .map(ContextItem::seq)
                    .filter(Objects::nonNull)
                    .toList();
            AnswerTrace trace = new AnswerTrace(traceId, identity, List.copyOf(scope.grantedSpaces()),
                    originalQuestion, scope.dimensions(), scope.asOf(), response.outcome(),
                    response.refusalReason(), response.degraded(), response.rounds(),
                    response.cached(), response.citations().size(), duration.toMillis(),
                    clock.instant(), conversationId, messageId, turnSeq, rewrittenQuestion,
                    bundle.strategy(), bundle.summaryVersion(), bundle.items().size(),
                    bundle.totalTokens(), contextDegraded, rewriteDegraded, recalledSeqs);
            traceStore.save(trace);
        } catch (RuntimeException ignored) {
            metrics.traceSaveFailed();
        }
    }

    /** Rejects a missing identity at the entry and normalizes the value used everywhere after. */
    private static String requireIdentity(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new UserNotAuthorizedException("The request identity is missing");
        }
        return userId.strip();
    }

    private static Duration elapsedSince(long startedAtNanos) {
        return Duration.ofNanos(Math.max(0, System.nanoTime() - startedAtNanos));
    }
}
