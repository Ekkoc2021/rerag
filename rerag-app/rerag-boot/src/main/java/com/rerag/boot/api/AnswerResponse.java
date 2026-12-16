package com.rerag.boot.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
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
 */
public record AnswerResponse(String outcome, String answer, List<Citation> citations,
                             String refusalReason, String refusalDetail, boolean degraded,
                             String degradationReason, int rounds, boolean cached, String traceId,
                             @JsonIgnore String originalAnswer,
                             @JsonIgnore String originalRefusalDetail) {

    public AnswerResponse {
        citations = List.copyOf(Objects.requireNonNull(citations, "citations"));
    }

    /** Minimal citable evidence: source identity and the same truncated text view the model saw. */
    public record Citation(String chunkId, long documentVersion, String sourceAnchor, String text) {
    }
}
