package com.rerag.boot.api;

import com.rerag.service.cache.CachedAnswer;
import com.rerag.service.reasoning.ReasoningOutcome;
import com.rerag.service.reasoning.ReasoningResult;
import com.rerag.service.reasoning.RefusalReason;
import com.rerag.service.reasoning.prompt.PromptText;
import java.util.List;

/**
 * Maps the typed reasoning result onto the public answer envelope without inventing fields.
 * Public answers use citation numbers that follow the returned citation list, citation text uses
 * the same truncated view as generation/verification, refusal details are either a stable code or
 * a bounded model reason, and degradation reasons are stable lower-case codes. The caller supplies
 * the trace id because only the answer orchestration knows which trace covers this response.
 *
 * <p>{@link #toCachedResponse(CachedAnswer, String)} maps a stored verified answer with
 * {@code cached=true} and no reasoning metadata because the graph did not run.
 */
public final class AnswerResponseMapper {

    static final int MAX_PUBLIC_REFUSAL_DETAIL = 200;
    static final String VERIFICATION_FAILED_DETAIL = "verification_failed";

    public AnswerResponse toResponse(ReasoningResult result, String traceId) {
        return toResponse(result, traceId, null, null, null);
    }

    public AnswerResponse toResponse(ReasoningResult result, String traceId,
                                     String conversationId, String messageId,
                                     String rewrittenQuestion) {
        List<AnswerResponse.Citation> citations = result.citations().stream()
                .map(hit -> new AnswerResponse.Citation(hit.chunkId(), hit.documentVersion(),
                        hit.sourceAnchor(), PromptText.evidenceText(hit.text())))
                .toList();
        return new AnswerResponse(
                result.outcome().name(),
                CitationMarkerMapper.rewrite(result.answer(), result.citations(),
                        result.assessments()),
                citations,
                result.refusalReason() == null ? null : result.refusalReason().name(),
                publicRefusalDetail(result),
                result.degraded(),
                publicDegradationReason(result.degraded(), result.degradationReason()),
                result.rounds(),
                false,
                traceId,
                result.answer(),
                result.refusalDetail(),
                conversationId,
                messageId,
                rewrittenQuestion);
    }

    public AnswerResponse toCachedResponse(CachedAnswer cached, String traceId) {
        return toCachedResponse(cached, traceId, null, null, null);
    }

    /**
     * Maps a cache entry back to the wire envelope. The entry already holds the public answer text
     * and citation view, so no marker rewrite is repeated. There is no original pre-sanitised
     * detail to retain for audit.
     */
    public AnswerResponse toCachedResponse(CachedAnswer cached, String traceId,
                                           String conversationId, String messageId,
                                           String rewrittenQuestion) {
        List<AnswerResponse.Citation> citations = cached.citations().stream()
                .map(citation -> new AnswerResponse.Citation(citation.chunkId(),
                        citation.documentVersion(), citation.sourceAnchor(), citation.text()))
                .toList();
        return new AnswerResponse(ReasoningOutcome.ANSWER_READY.name(), cached.answer(), citations,
                null, null, false, null, 0, true, traceId, null, null,
                conversationId, messageId, rewrittenQuestion);
    }

    private static String publicRefusalDetail(ReasoningResult result) {
        RefusalReason reason = result.refusalReason();
        if (reason == RefusalReason.VERIFICATION_FAILED) {
            return VERIFICATION_FAILED_DETAIL;
        }
        if (reason == RefusalReason.GENERATION_REFUSED) {
            return publicGenerationRefusal(result.refusalDetail());
        }
        return null;
    }

    private static String publicGenerationRefusal(String detail) {
        if (detail == null || detail.isBlank()) {
            return null;
        }
        String normalized = detail.replace("\r\n", " ")
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replaceAll("\\s+", " ")
                .strip();
        if (normalized.codePointCount(0, normalized.length()) <= MAX_PUBLIC_REFUSAL_DETAIL) {
            return normalized;
        }
        int end = normalized.offsetByCodePoints(0, MAX_PUBLIC_REFUSAL_DETAIL);
        return normalized.substring(0, end) + "…";
    }

    private static String publicDegradationReason(boolean degraded, String reason) {
        if (!degraded) {
            return null;
        }
        if (reason == null) {
            return "degraded";
        }
        if (reason.equals("MODEL_FALLBACK") || reason.startsWith("MODEL_FALLBACK+")) {
            return "model_fallback";
        }
        return switch (reason) {
            case "PLANNER_CONTRACT_VIOLATION" -> "planner_contract_violation";
            case "REFLECTION_CONTRACT_VIOLATION" -> "reflection_contract_violation";
            case "GENERATION_CONTRACT_VIOLATION" -> "generation_contract_violation";
            default -> "degraded";
        };
    }
}
