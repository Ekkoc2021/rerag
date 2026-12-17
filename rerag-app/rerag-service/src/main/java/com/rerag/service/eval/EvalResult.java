package com.rerag.service.eval;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.rerag.service.reasoning.RefusalReason;
import java.util.List;
import java.util.Objects;

/**
 * Per-case evaluation result. {@code matchedKeywords} and {@code missingKeywords} partition the
 * case's expected keywords using exact, case-sensitive substring matching over the final answer
 * text; both are empty when the case expects no keywords. {@code citationMatched} is true when no
 * citation document is expected, otherwise when a returned citation's chunk id equals or is
 * prefixed by {@code "<expectedDocumentId>:"}. {@code outcome} is {@link EvalOutcome#ERROR} when the
 * reasoning run threw, in which case {@code error} carries the failure description.
 */
@JsonPropertyOrder({"caseId", "category", "shouldRefuse", "outcome", "refusalReason",
        "answerPresent", "matchedKeywords", "missingKeywords", "citationMatched",
        "expectedCitationDocumentId", "refusalCorrect", "latencyMillis", "degraded", "error"})
public record EvalResult(String caseId, EvalCategory category, boolean shouldRefuse,
                         EvalOutcome outcome, RefusalReason refusalReason, boolean answerPresent,
                         List<String> matchedKeywords, List<String> missingKeywords,
                         boolean citationMatched, String expectedCitationDocumentId,
                         boolean refusalCorrect, long latencyMillis, boolean degraded,
                         String error) {

    public EvalResult {
        if (Objects.requireNonNull(caseId, "caseId").isBlank()) {
            throw new IllegalArgumentException("caseId must not be blank");
        }
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(outcome, "outcome");
        matchedKeywords = List.copyOf(Objects.requireNonNull(matchedKeywords, "matchedKeywords"));
        missingKeywords = List.copyOf(Objects.requireNonNull(missingKeywords, "missingKeywords"));
        if (latencyMillis < 0) {
            throw new IllegalArgumentException("latencyMillis must not be negative");
        }
        if (error != null && error.isBlank()) {
            throw new IllegalArgumentException("error must not be blank when present");
        }
    }
}
