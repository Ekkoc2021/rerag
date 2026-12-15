package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;
import java.util.Objects;

/**
 * Trace and result of one reasoning run. {@code ANSWER_READY} carries the verified answer text and
 * the evidence its citation markers actually used. Refused and escalated runs carry no answer and
 * no evidence so callers cannot mistake an unverified draft or unrelated retrieval candidate for a
 * supported answer. {@link RefusalReason#VERIFICATION_FAILED} keeps the rejected draft in
 * {@code answerDraft} for audit and a concrete violation in {@code refusalDetail}, while leaving
 * {@code answer} and {@code citations} empty. {@link RefusalReason#GENERATION_REFUSED} keeps the
 * model-provided refusal reason in {@code refusalDetail}; it is a normal refusal, not a
 * degradation. No other refusal may carry a detail. A degraded run may still answer; otherwise the
 * degradation reason is recorded for operations without being surfaced as part of the business
 * answer.
 */
public record ReasoningResult(ReasoningOutcome outcome, RefusalReason refusalReason,
                              String refusalDetail, int rounds,
                              List<SubQuestion> subQuestions, List<Assessment> assessments,
                              List<EvidenceHit> citations, String answer, String answerDraft,
                              boolean degraded, String degradationReason) {

    public ReasoningResult {
        Objects.requireNonNull(outcome, "outcome");
        if (rounds < 0) {
            throw new IllegalArgumentException("rounds must not be negative");
        }
        subQuestions = List.copyOf(Objects.requireNonNull(subQuestions, "subQuestions"));
        assessments = List.copyOf(Objects.requireNonNull(assessments, "assessments"));
        citations = List.copyOf(Objects.requireNonNull(citations, "citations"));
        requireConsistentOutcome(outcome, refusalReason, refusalDetail, citations, answer,
                answerDraft);
        requireDegradation(degraded, degradationReason);
        requireUnavailableIsDegraded(outcome, refusalReason, degraded);
    }

    private static void requireConsistentOutcome(ReasoningOutcome outcome, RefusalReason reason,
                                                 String refusalDetail, List<EvidenceHit> citations,
                                                 String answer, String answerDraft) {
        if (outcome == ReasoningOutcome.ANSWER_READY) {
            requireAnswerReady(reason, refusalDetail, citations, answer, answerDraft);
            return;
        }
        requireRefusedOrEscalated(outcome, reason, citations, answer);
        requireRefusalDetail(reason, refusalDetail);
        requireAnswerDraft(reason, answerDraft);
        requireOutcomeKind(outcome, reason);
    }

    private static void requireAnswerReady(RefusalReason reason, String refusalDetail,
                                           List<EvidenceHit> citations, String answer,
                                           String answerDraft) {
        if (reason != null) {
            throw new IllegalArgumentException("ANSWER_READY requires no refusal reason");
        }
        if (refusalDetail != null) {
            throw new IllegalArgumentException("ANSWER_READY must not carry a refusal detail");
        }
        if (citations.isEmpty()) {
            throw new IllegalArgumentException("ANSWER_READY requires cited evidence");
        }
        if (answer == null || answer.isBlank()) {
            throw new IllegalArgumentException("ANSWER_READY requires a non-empty answer");
        }
        if (answerDraft != null) {
            throw new IllegalArgumentException("ANSWER_READY must not carry an answer draft");
        }
    }

    private static void requireRefusedOrEscalated(ReasoningOutcome outcome, RefusalReason reason,
                                                  List<EvidenceHit> citations, String answer) {
        if (reason == null || !citations.isEmpty() || answer != null) {
            throw new IllegalArgumentException(
                    outcome + " requires a refusal reason and no answer or evidence");
        }
    }

    private static void requireRefusalDetail(RefusalReason reason, String refusalDetail) {
        boolean detailAllowed = reason == RefusalReason.VERIFICATION_FAILED
                || reason == RefusalReason.GENERATION_REFUSED;
        if (detailAllowed && (refusalDetail == null || refusalDetail.isBlank())) {
            throw new IllegalArgumentException(reason + " requires a non-empty refusal detail");
        }
        if (!detailAllowed && refusalDetail != null) {
            throw new IllegalArgumentException("only VERIFICATION_FAILED and GENERATION_REFUSED"
                    + " may carry a refusal detail");
        }
    }

    private static void requireAnswerDraft(RefusalReason reason, String answerDraft) {
        if (reason == RefusalReason.VERIFICATION_FAILED) {
            if (answerDraft == null || answerDraft.isBlank()) {
                throw new IllegalArgumentException(
                        "VERIFICATION_FAILED requires the rejected answer draft for audit");
            }
        } else if (answerDraft != null) {
            throw new IllegalArgumentException("only VERIFICATION_FAILED may carry an answer draft");
        }
    }

    private static void requireOutcomeKind(ReasoningOutcome outcome, RefusalReason reason) {
        if (outcome == ReasoningOutcome.ESCALATED && reason != RefusalReason.OUT_OF_SCOPE) {
            throw new IllegalArgumentException("ESCALATED requires OUT_OF_SCOPE");
        }
        if (outcome == ReasoningOutcome.REFUSED && reason == RefusalReason.OUT_OF_SCOPE) {
            throw new IllegalArgumentException("OUT_OF_SCOPE must be ESCALATED");
        }
    }

    private static void requireDegradation(boolean degraded, String degradationReason) {
        if (degraded) {
            if (degradationReason == null || degradationReason.isBlank()) {
                throw new IllegalArgumentException("a degraded result requires a degradation reason");
            }
        } else if (degradationReason != null) {
            throw new IllegalArgumentException(
                    "a non-degraded result must not carry a degradation reason");
        }
    }

    private static void requireUnavailableIsDegraded(ReasoningOutcome outcome, RefusalReason reason,
                                                      boolean degraded) {
        if (outcome != ReasoningOutcome.REFUSED || degraded) {
            return;
        }
        if (reason == RefusalReason.REFLECTION_UNAVAILABLE
                || reason == RefusalReason.GENERATION_UNAVAILABLE) {
            throw new IllegalArgumentException(reason + " requires degraded=true");
        }
    }
}
