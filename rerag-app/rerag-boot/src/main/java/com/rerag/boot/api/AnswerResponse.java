package com.rerag.boot.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Objects;

/**
 * Public answer envelope. It maps only the fields of the reasoning result that a client may see;
 * the internal sub-questions, assessments and rejected draft are not exposed. A refused result
 * therefore carries no answer and an empty citation list.
 *
 * <p>{@code originalAnswer} and {@code originalRefusalDetail} retain the pre-sanitised values for
 * server-side audit. They are deliberately excluded from JSON.
 *
 * <p>{@code cached} is a JSON contract addition: {@code true} means the response was served from
 * the verified-answer cache without running the reasoning graph or calling the model. When it is
 * true, {@code rounds} is zero because no reasoning run happened; the answer and citation list are
 * byte-for-byte the values that were cached. It is {@code false} for every freshly computed
 * response, including refusals and degraded answers.
 *
 * <p>{@code traceId} identifies the per-answer trace stored by the server. It is always present on
 * a successful answer response (fresh or cached) and can be read back with
 * {@code GET /api/v1/traces/{traceId}} by the same identity.
 *
 * <p>{@code conversationId}, {@code messageId} and {@code rewrittenQuestion} are optional and
 * omitted from JSON when absent, so single-turn responses keep their previous shape.
 */
public record AnswerResponse(String outcome, String answer, List<Citation> citations,
                             String refusalReason, String refusalDetail, boolean degraded,
                             String degradationReason, int rounds, boolean cached, String traceId,
                             @JsonIgnore String originalAnswer,
                             @JsonIgnore String originalRefusalDetail,
                             @JsonInclude(JsonInclude.Include.NON_NULL) String conversationId,
                             @JsonInclude(JsonInclude.Include.NON_NULL) String messageId,
                             @JsonInclude(JsonInclude.Include.NON_NULL) String rewrittenQuestion) {

    /** Compatibility constructor for single-turn responses. */
    public AnswerResponse(String outcome, String answer, List<Citation> citations,
                          String refusalReason, String refusalDetail, boolean degraded,
                          String degradationReason, int rounds, boolean cached, String traceId,
                          String originalAnswer, String originalRefusalDetail) {
        this(outcome, answer, citations, refusalReason, refusalDetail, degraded,
                degradationReason, rounds, cached, traceId, originalAnswer, originalRefusalDetail,
                null, null, null);
    }

    public AnswerResponse {
        citations = List.copyOf(Objects.requireNonNull(citations, "citations"));
    }

    /** Returns a copy carrying the multi-turn correlation and rewrite fields. */
    public AnswerResponse withConversation(String conversationId, String messageId,
                                           String rewrittenQuestion) {
        return new AnswerResponse(outcome, answer, citations, refusalReason, refusalDetail,
                degraded, degradationReason, rounds, cached, traceId, originalAnswer,
                originalRefusalDetail, conversationId, messageId, rewrittenQuestion);
    }

    /** Minimal citable evidence: source identity and the same truncated text view the model saw. */
    public record Citation(String chunkId, long documentVersion, String sourceAnchor, String text) {
    }
}
