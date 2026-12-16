package com.rerag.boot.api;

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
 * influence region, channel or time through the question text; they are copied from the request
 * fields only, and the applicability time defaults to the server clock.
 */
public final class AnswerRequestMapper {

    private final Clock clock;

    public AnswerRequestMapper(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public ReasoningRequest toReasoningRequest(AnswerRequest request, Set<String> grantedSpaces) {
        Objects.requireNonNull(request, "request");
        RequestScope scope = new RequestScope(
                request.productCode().trim(),
                request.region().trim(),
                request.channel().trim(),
                applicabilityTime(request.asOf()),
                grantedSpaces);
        return new ReasoningRequest(request.question().trim(), scope);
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
