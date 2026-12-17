package com.rerag.boot.api;

import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.RequestScope;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Set;

/**
 * Validates the wire request and combines it with the server-resolved grants. The caller cannot
 * influence dimensions or time through the question text; dimensions are merged from the generic
 * map and legacy fields only, validated against the granted knowledge-space schemas, and the
 * applicability time defaults to the server clock.
 */
public final class AnswerRequestMapper {

    private final Clock clock;
    private final DimensionScopeResolver scopeResolver;

    public AnswerRequestMapper(Clock clock) {
        this(clock, KnowledgeSpaceSchemaRegistry.legacyDefault());
    }

    public AnswerRequestMapper(Clock clock, KnowledgeSpaceSchemaRegistry registry) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.scopeResolver = new DimensionScopeResolver(registry);
    }

    public ReasoningRequest toReasoningRequest(AnswerRequest request, Set<String> grantedSpaces) {
        Objects.requireNonNull(request, "request");
        String question = request.question();
        boolean questionInvalid = question == null || question.isBlank();
        DimensionScopeResolver.ResolvedScope resolved;
        try {
            resolved = scopeResolver.resolveScope(
                    request.productCode(), request.region(), request.channel(),
                    request.dimensions(), grantedSpaces);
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
                resolved.allowedDimensions(), applicabilityTime(request.asOf()),
                resolved.effectiveSpaces());
        return new ReasoningRequest(question.trim(), scope);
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
