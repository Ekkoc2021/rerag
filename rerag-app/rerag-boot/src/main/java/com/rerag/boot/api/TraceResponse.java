package com.rerag.boot.api;

import com.rerag.service.observ.AnswerTrace;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Whitelisted HTTP view of an answer trace. It is deliberately a separate record so the endpoint
 * never gains a field just because the internal trace record does; answer text, evidence bodies,
 * refusal details and other internal reasoning data are not part of this contract. Generic
 * {@code dimensions} are exposed as a map.
 *
 * <p>Multi-turn fields are optional: single-turn traces serialize them as null. The response
 * never includes raw context text, only strategy/version/count/degraded metadata.
 */
public record TraceResponse(
        String traceId,
        String userId,
        List<String> knowledgeSpaces,
        String question,
        Map<String, String> dimensions,
        Instant asOf,
        String outcome,
        String refusalReason,
        boolean degraded,
        int rounds,
        boolean cached,
        int citationCount,
        long durationMillis,
        Instant createdAt,
        String conversationId,
        String messageId,
        Long turnSeq,
        String rewrittenQuestion,
        String contextStrategy,
        String summaryVersion,
        Integer contextItemCount,
        Integer contextTokens,
        Boolean contextDegraded,
        Boolean rewriteDegraded,
        List<Long> recalledSeqs) {

    public TraceResponse {
        knowledgeSpaces = List.copyOf(Objects.requireNonNull(knowledgeSpaces, "knowledgeSpaces"));
        dimensions = Objects.requireNonNull(dimensions, "dimensions");
        recalledSeqs = recalledSeqs == null ? null : List.copyOf(recalledSeqs);
    }

    public static TraceResponse from(AnswerTrace trace) {
        Objects.requireNonNull(trace, "trace");
        return new TraceResponse(trace.traceId(), trace.userId(), trace.knowledgeSpaces(),
                trace.question(), trace.dimensions(), trace.asOf(), trace.outcome(),
                trace.refusalReason(), trace.degraded(), trace.rounds(), trace.cached(),
                trace.citationCount(), trace.durationMillis(), trace.createdAt(),
                trace.conversationId(), trace.messageId(), trace.turnSeq(),
                trace.rewrittenQuestion(), trace.contextStrategy(), trace.summaryVersion(),
                trace.contextItemCount(), trace.contextTokens(), trace.contextDegraded(),
                trace.rewriteDegraded(), trace.recalledSeqs());
    }
}
