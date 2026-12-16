package com.rerag.boot.api;

import com.rerag.service.reasoning.ReasoningGraph;
import com.rerag.service.reasoning.ReasoningResult;
import java.util.Objects;
import java.util.Set;

/**
 * Orchestrates one answer request: resolve grants from the server identity, map the validated
 * request into the reasoning scope, run the graph, and map its typed result back to the wire
 * envelope. The graph's operational failures propagate to the exception handler so they keep
 * their 503 semantics instead of becoming business refusals.
 */
public final class AnswerService {

    private final ReasoningGraph reasoningGraph;
    private final UserGrantResolver userGrantResolver;
    private final AnswerRequestMapper requestMapper;
    private final AnswerResponseMapper responseMapper;

    public AnswerService(ReasoningGraph reasoningGraph, UserGrantResolver userGrantResolver,
                         AnswerRequestMapper requestMapper, AnswerResponseMapper responseMapper) {
        this.reasoningGraph = Objects.requireNonNull(reasoningGraph, "reasoningGraph");
        this.userGrantResolver = Objects.requireNonNull(userGrantResolver, "userGrantResolver");
        this.requestMapper = Objects.requireNonNull(requestMapper, "requestMapper");
        this.responseMapper = Objects.requireNonNull(responseMapper, "responseMapper");
    }

    public AnswerResponse answer(String userId, AnswerRequest request) {
        // Fail closed exactly like a missing identity: an empty grant set must not become a valid
        // empty scope that could still be answered or leak a different refusal reason.
        Set<String> grantedSpaces = userGrantResolver.resolve(userId)
                .filter(spaces -> !spaces.isEmpty())
                .orElseThrow(() -> new UserNotAuthorizedException(
                        "The request identity has no granted knowledge spaces"));
        ReasoningResult result = reasoningGraph.run(
                requestMapper.toReasoningRequest(request, grantedSpaces));
        return responseMapper.toResponse(result);
    }
}
