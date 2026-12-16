package com.rerag.boot.api;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.CacheKey;
import com.rerag.service.cache.CachedAnswer;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.config.AnswerCacheProperties;
import com.rerag.service.observ.AnswerTrace;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.reasoning.ReasoningOutcome;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.ReasoningResult;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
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
 * <p>When a verified-answer cache and a knowledge epoch are supplied (development/memory mode),
 * a matching entry is returned without calling the graph or the model. Only a fresh
 * {@code ANSWER_READY}, non-degraded result with an answer and citations is stored. Refusals,
 * escalations and degraded answers are never cached. The TTL and the pipeline version that scopes
 * entries come from {@link AnswerCacheProperties}.
 *
 * <p>Every successful outcome gets a fresh trace id and one {@link AnswerTrace}, including cache
 * hits, refusals, escalations and degraded answers. The caller identity is stripped once at the
 * entry and the stripped value is used for grant resolution, the trace and owner comparison. Trace
 * capture is fail-open: an unavailable {@link TraceStore} (or an exception while building the
 * snapshot) is counted by {@code rerag.traces.failed} and ignored so diagnostics can never turn a
 * valid answer into an error. When no store is wired, trace ids are still returned but nothing is
 * retained. Metrics are likewise optional and fail-open ({@link AnswerMetrics#disabled()}).
 *
 * <p>Duration is measured once per request and the same {@link Duration} is stored on the trace
 * and recorded by the timer. Authorization failures are counted as unauthorized, not as errors.
 */
public final class AnswerService {

    private final ReasoningGraph reasoningGraph;
    private final UserGrantResolver userGrantResolver;
    private final AnswerRequestMapper requestMapper;
    private final AnswerResponseMapper responseMapper;
    private final AnswerCache answerCache;
    private final KnowledgeEpoch knowledgeEpoch;
    private final TraceStore traceStore;
    private final AnswerMetrics metrics;
    private final Clock clock;
    private final AnswerCacheProperties cacheProperties;

    public AnswerService(ReasoningGraph reasoningGraph, UserGrantResolver userGrantResolver,
                         AnswerRequestMapper requestMapper, AnswerResponseMapper responseMapper,
                         AnswerCache answerCache, KnowledgeEpoch knowledgeEpoch,
                         TraceStore traceStore, AnswerMetrics metrics, Clock clock,
                         AnswerCacheProperties cacheProperties) {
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
    }

    public AnswerResponse answer(String userId, AnswerRequest request) {
        long startedAtNanos = System.nanoTime();
        metrics.answerStarted();
        try {
            String identity = requireIdentity(userId);
            String traceId = UUID.randomUUID().toString();
            // Fail closed exactly like a missing identity: an empty grant set must not become a
            // valid empty scope that could still be answered or leak a different refusal reason.
            Set<String> grantedSpaces = userGrantResolver.resolve(identity)
                    .filter(spaces -> !spaces.isEmpty())
                    .orElseThrow(() -> new UserNotAuthorizedException(
                            "The request identity has no granted knowledge spaces"));
            ReasoningRequest reasoningRequest =
                    requestMapper.toReasoningRequest(request, grantedSpaces);
            Optional<CacheKey> cacheKey = cacheKey(reasoningRequest);
            if (cacheKey.isPresent()) {
                Optional<CachedAnswer> cached = answerCache.get(cacheKey.get());
                if (cached.isPresent()) {
                    AnswerResponse response =
                            responseMapper.toCachedResponse(cached.get(), traceId);
                    Duration duration = elapsedSince(startedAtNanos);
                    saveTrace(traceId, identity, grantedSpaces, reasoningRequest, response,
                            duration);
                    metrics.answerRecorded(response);
                    metrics.answerDuration(duration);
                    return response;
                }
            }
            ReasoningResult result = reasoningGraph.run(reasoningRequest);
            AnswerResponse response = responseMapper.toResponse(result, traceId);
            if (cacheKey.isPresent() && cacheable(result)) {
                answerCache.put(cacheKey.get(), toCachedAnswer(response), cacheProperties.ttl());
            }
            Duration duration = elapsedSince(startedAtNanos);
            saveTrace(traceId, identity, grantedSpaces, reasoningRequest, response, duration);
            metrics.answerRecorded(response);
            metrics.answerDuration(duration);
            return response;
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

    private Optional<CacheKey> cacheKey(ReasoningRequest request) {
        if (answerCache == null || knowledgeEpoch == null) {
            return Optional.empty();
        }
        return CacheKey.from(request, knowledgeEpoch.current(),
                cacheProperties.pipelineVersion());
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

    /**
     * Snapshots the public result for diagnostics. Deliberately fail-open: tracing must not change
     * the answer contract, so both snapshot construction and storage failures are swallowed and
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
                    request.question(), request.scope().productCode(), request.scope().region(),
                    request.scope().channel(), request.scope().asOf(), response.outcome(),
                    response.refusalReason(), response.degraded(), response.rounds(),
                    response.cached(), response.citations().size(), duration.toMillis(),
                    clock.instant());
            traceStore.save(trace);
        } catch (RuntimeException ignored) {
            // Diagnostic only: an unavailable trace backend must not fail the answer.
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
