package com.rerag.boot.api;

import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.context.ContextSanitizer;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.RequestScope;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Validates the wire request and combines it with the server-resolved grants. The caller cannot
 * influence dimensions or time through the question text; dimensions come only from the generic
 * map and are validated against the granted knowledge-space schemas, and the applicability time
 * defaults to the server clock.
 */
public final class AnswerRequestMapper {

    private final Clock clock;
    private final DimensionScopeResolver scopeResolver;
    private final Set<String> multiTopicVersions;

    public AnswerRequestMapper(Clock clock) {
        this(clock, KnowledgeSpaceSchemaRegistry.openDefault());
    }

    public AnswerRequestMapper(Clock clock, KnowledgeSpaceSchemaRegistry registry) {
        this(clock, registry, Set.of());
    }

    public AnswerRequestMapper(Clock clock, KnowledgeSpaceSchemaRegistry registry, Set<String> versions) {
        this.multiTopicVersions = Set.copyOf(versions);
        this.clock = Objects.requireNonNull(clock, "clock");
        this.scopeResolver = new DimensionScopeResolver(registry);
    }

    public ReasoningRequest toReasoningRequest(AnswerRequest request, Set<String> grantedSpaces) {
        Objects.requireNonNull(request, "request");
        return toReasoningRequest(request.question(), request.dimensions(), request.asOf(),
                grantedSpaces);
    }

    /**
     * Builds a reasoning request from explicit question, dimensions and applicability time. The
     * multi-turn path uses this after resolving conversation dimension inheritance.
     */
    public ReasoningRequest toReasoningRequest(String question, Map<String, String> dimensions,
                                               String asOf, Set<String> grantedSpaces) {
        if (question != null && !question.isBlank()) {
            validateQuestionSyntax(question);
        }
        boolean questionInvalid = question == null || question.isBlank();
        DimensionScopeResolver.ResolvedScope resolved;
        try {
            resolved = scopeResolver.resolveScope(dimensions, grantedSpaces);
        } catch (InvalidRequestFieldException scopeFailure) {
            if (questionInvalid) {
                throw new InvalidRequestFieldException("question",
                        "must not be blank; " + scopeFailure.getMessage());
            }
            throw scopeFailure;
        }
        if (questionInvalid) {
            throw new InvalidRequestFieldException("question", "must not be blank");
        }
        RequestScope scope = new RequestScope(resolved.dimensions(),
                resolved.allowedDimensions(), applicabilityTime(asOf),
                resolved.effectiveSpaces(), multiTopicVersions);
        return new ReasoningRequest(question.trim(), scope);
    }

    /**
     * Rejects blank questions, NUL and other control characters with a 400 field error. The
     * multi-turn path calls this before loading a conversation or running a rewriter so invalid
     * input never reaches persistence or model prompts.
     */
    public static void validateQuestionSyntax(String question) {
        if (question == null || question.isBlank()) {
            throw new InvalidRequestFieldException("question", "must not be blank");
        }
        if (question.indexOf('\0') >= 0) {
            throw new InvalidRequestFieldException("question", "must not contain NUL");
        }
        if (ContextSanitizer.hasControlCharacter(question)) {
            throw new InvalidRequestFieldException("question",
                    "must not contain control characters");
        }
    }

    private Instant applicabilityTime(String asOf) {
        if (asOf == null || asOf.isBlank()) {
            return clock.instant();
        }
        try {
            return OffsetDateTime.parse(asOf.trim()).toInstant();
        } catch (DateTimeParseException failure) {
            throw new InvalidRequestFieldException("asOf",
                    "must be an ISO-8601 date-time with an offset");
        }
    }
}
