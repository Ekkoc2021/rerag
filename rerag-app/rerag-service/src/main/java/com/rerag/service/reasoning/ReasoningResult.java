package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;
import java.util.Objects;

/**
 * Trace and result of one reasoning run. Refused and escalated runs carry no evidence so callers
 * cannot mistake unrelated retrieval candidates for a supported answer.
 */
public record ReasoningResult(ReasoningOutcome outcome, RefusalReason refusalReason, int rounds,
                              List<SubQuestion> subQuestions, List<Assessment> assessments,
                              List<EvidenceHit> evidence) {

    public ReasoningResult {
        Objects.requireNonNull(outcome, "outcome");
        if (rounds < 0) {
            throw new IllegalArgumentException("rounds must not be negative");
        }
        subQuestions = List.copyOf(Objects.requireNonNull(subQuestions, "subQuestions"));
        assessments = List.copyOf(Objects.requireNonNull(assessments, "assessments"));
        evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence"));
        requireConsistentOutcome(outcome, refusalReason, evidence);
    }

    private static void requireConsistentOutcome(ReasoningOutcome outcome, RefusalReason reason,
                                                 List<EvidenceHit> evidence) {
        if (outcome == ReasoningOutcome.ANSWER_READY) {
            if (reason != null || evidence.isEmpty()) {
                throw new IllegalArgumentException("ANSWER_READY requires cited evidence and no refusal reason");
            }
            return;
        }
        if (reason == null || !evidence.isEmpty()) {
            throw new IllegalArgumentException(outcome + " requires a refusal reason and no evidence");
        }
        if (outcome == ReasoningOutcome.ESCALATED && reason != RefusalReason.OUT_OF_SCOPE) {
            throw new IllegalArgumentException("ESCALATED requires OUT_OF_SCOPE");
        }
        if (outcome == ReasoningOutcome.REFUSED && reason == RefusalReason.OUT_OF_SCOPE) {
            throw new IllegalArgumentException("OUT_OF_SCOPE must be ESCALATED");
        }
    }
}
