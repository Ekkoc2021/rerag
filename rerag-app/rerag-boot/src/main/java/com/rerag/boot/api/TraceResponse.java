package com.rerag.boot.api;

import com.rerag.service.observ.AnswerTrace;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Whitelisted HTTP view of an answer trace. It is deliberately a separate record so the endpoint
 * never gains a field just because the internal trace record does; answer text, evidence bodies,
 * refusal details and other internal reasoning data are not part of this contract. The generic
 * {@code dimensions} map is authoritative; legacy productCode/region/channel fields are derived
 * from it when present for backward compatibility.
 */
public record TraceResponse(
        String traceId,
        String userId,
        List<String> knowledgeSpaces,
        String question,
        Map<String, String> dimensions,
        String productCode,
        String region,
        String channel,
        Instant asOf,
        String outcome,
        String refusalReason,
        boolean degraded,
        int rounds,
        boolean cached,
        int citationCount,
        long durationMillis,
        Instant createdAt) {

    public TraceResponse {
        knowledgeSpaces = List.copyOf(Objects.requireNonNull(knowledgeSpaces, "knowledgeSpaces"));
        dimensions = Objects.requireNonNull(dimensions, "dimensions");
    }

    public static TraceResponse from(AnswerTrace trace) {
        Objects.requireNonNull(trace, "trace");
        return new TraceResponse(trace.traceId(), trace.userId(), trace.knowledgeSpaces(),
                trace.question(), trace.dimensions(), trace.productCode(), trace.region(),
                trace.channel(), trace.asOf(), trace.outcome(), trace.refusalReason(),
                trace.degraded(), trace.rounds(), trace.cached(), trace.citationCount(),
                trace.durationMillis(), trace.createdAt());
    }
}
