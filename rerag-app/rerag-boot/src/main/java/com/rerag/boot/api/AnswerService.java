package com.rerag.boot.api;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.CacheKey;
import com.rerag.service.cache.CachedAnswer;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.config.AnswerCacheProperties;
import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.reasoning.ReasoningOutcome;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.ReasoningResult;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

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
 */
public final class AnswerService {

    private final ReasoningGraph reasoningGraph;
    private final UserGrantResolver userGrantResolver;
    private final AnswerRequestMapper requestMapper;
    private final AnswerResponseMapper responseMapper;
    private final AnswerCache answerCache;
    private final KnowledgeEpoch knowledgeEpoch;
    private final Clock clock;
    private final AnswerCacheProperties cacheProperties;

    public AnswerService(ReasoningGraph reasoningGraph, UserGrantResolver userGrantResolver,
                         AnswerRequestMapper requestMapper, AnswerResponseMapper responseMapper,
                         AnswerCache answerCache, KnowledgeEpoch knowledgeEpoch, Clock clock,
                         AnswerCacheProperties cacheProperties) {
        this.reasoningGraph = Objects.requireNonNull(reasoningGraph, "reasoningGraph");
        this.userGrantResolver = Objects.requireNonNull(userGrantResolver, "userGrantResolver");
        this.requestMapper = Objects.requireNonNull(requestMapper, "requestMapper");
        this.responseMapper = Objects.requireNonNull(responseMapper, "responseMapper");
        this.answerCache = answerCache;
        this.knowledgeEpoch = knowledgeEpoch;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.cacheProperties = Objects.requireNonNull(cacheProperties, "cacheProperties");
    }

    public AnswerResponse answer(String userId, AnswerRequest request) {
        // Fail closed exactly like a missing identity: an empty grant set must not become a valid
        // empty scope that could still be answered or leak a different refusal reason.
        Set<String> grantedSpaces = userGrantResolver.resolve(userId)
                .filter(spaces -> !spaces.isEmpty())
                .orElseThrow(() -> new UserNotAuthorizedException(
                        "The request identity has no granted knowledge spaces"));
        ReasoningRequest reasoningRequest =
                requestMapper.toReasoningRequest(request, grantedSpaces);
        Optional<CacheKey> cacheKey = cacheKey(reasoningRequest);
        if (cacheKey.isPresent()) {
            Optional<CachedAnswer> cached = answerCache.get(cacheKey.get());
            if (cached.isPresent()) {
                return responseMapper.toCachedResponse(cached.get());
            }
        }
        ReasoningResult result = reasoningGraph.run(reasoningRequest);
        AnswerResponse response = responseMapper.toResponse(result);
        if (cacheKey.isPresent() && cacheable(result)) {
            answerCache.put(cacheKey.get(), toCachedAnswer(response), cacheProperties.ttl());
        }
        return response;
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
}
