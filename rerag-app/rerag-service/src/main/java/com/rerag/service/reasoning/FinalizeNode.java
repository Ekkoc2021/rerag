package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the final trace/result. Every non-answer path fails closed with no evidence: conflicts
 * refuse instead of choosing a side, and gaps that survived the round budget refuse as no evidence.
 * A reflection contract violation refuses with {@link RefusalReason#REFLECTION_UNAVAILABLE}, never
 * disguised as missing evidence; a generation contract violation refuses with
 * {@link RefusalReason#GENERATION_UNAVAILABLE} and never falls back to an unverified draft.
 * An explicit generator refusal becomes {@link RefusalReason#GENERATION_REFUSED} and keeps the
 * model's reason in {@code refusalDetail} without degrading the run. A draft rejected by
 * deterministic verification becomes {@link RefusalReason#VERIFICATION_FAILED}, keeps the concrete
 * violation in {@code refusalDetail}, and is preserved only in {@code answerDraft} for audit. As a
 * last guard the current per-sub-question evidence is re-checked deterministically, so a conflict
 * spread across sub-questions or an inapplicable citation cannot slip into {@code ANSWER_READY}.
 * Only the most recent round of each sub-question counts; evidence replaced by a re-plan is not
 * part of the current answer and cannot create a conflict. Degraded runs keep their reason in the
 * result and graph state.
 */
final class FinalizeNode implements NodeAction {

    @Override
    public Map<String, Object> apply(OverAllState state) {
        RequestScope scope = state.value(ReasoningStateKeys.SCOPE, RequestScope.class)
                .orElseThrow(() -> new IllegalStateException("Reasoning scope is missing"));
        boolean escalated = state.value(ReasoningStateKeys.ESCALATED, false);
        boolean reflectionUnavailable = state.value(ReasoningStateKeys.REFLECTION_UNAVAILABLE, false);
        boolean generationUnavailable = state.value(ReasoningStateKeys.GENERATION_UNAVAILABLE, false);
        boolean generationRefused = state.value(ReasoningStateKeys.GENERATION_REFUSED, false);
        boolean verificationFailed = state.value(ReasoningStateKeys.VERIFICATION_FAILED, false);
        boolean degraded = state.value(ReasoningStateKeys.DEGRADED, false);
        String degradationReason = state.value(ReasoningStateKeys.DEGRADATION_REASON, "");
        String refusalDetail = state.value(ReasoningStateKeys.REFUSAL_DETAIL, "");
        int rounds = state.value(ReasoningStateKeys.ROUND, 0);
        String answer = state.value(ReasoningStateKeys.ANSWER, "");
        String answerDraft = state.value(ReasoningStateKeys.ANSWER_DRAFT, "");
        List<SubQuestion> subQuestions = StateAccess.list(state, ReasoningStateKeys.SUB_QUESTIONS);
        List<Assessment> assessments = StateAccess.list(state, ReasoningStateKeys.ASSESSMENTS);
        List<EvidenceHit> eligible = StateAccess.list(state, ReasoningStateKeys.ELIGIBLE_EVIDENCE);
        List<EvidenceHit> citations = StateAccess.list(state, ReasoningStateKeys.CITATIONS);
        List<EvidenceHit> currentEvidence = currentEvidence(state);

        ReasoningResult result = decide(scope, escalated, reflectionUnavailable, rounds,
                subQuestions, assessments, eligible, currentEvidence, degraded, degradationReason,
                generationUnavailable, generationRefused, verificationFailed, answer, answerDraft,
                citations, refusalDetail);
        Map<String, Object> update = new LinkedHashMap<>();
        // The graph state serializes top-level enum values as [type, name]; keep stable names in
        // state and the typed enums in ReasoningResult.
        update.put(ReasoningStateKeys.OUTCOME, result.outcome().name());
        update.put(ReasoningStateKeys.ELIGIBLE_EVIDENCE, result.citations());
        update.put(ReasoningStateKeys.CITATIONS, result.citations());
        update.put(ReasoningStateKeys.DEGRADED, result.degraded());
        if (result.answer() != null) {
            update.put(ReasoningStateKeys.ANSWER, result.answer());
        }
        if (result.refusalDetail() != null) {
            update.put(ReasoningStateKeys.REFUSAL_DETAIL, result.refusalDetail());
        }
        if (result.degradationReason() != null) {
            update.put(ReasoningStateKeys.DEGRADATION_REASON, result.degradationReason());
        }
        update.put(ReasoningStateKeys.RESULT, result);
        if (result.refusalReason() != null) {
            update.put(ReasoningStateKeys.REFUSAL_REASON, result.refusalReason().name());
        }
        return update;
    }

    private static ReasoningResult decide(RequestScope scope, boolean escalated,
                                          boolean reflectionUnavailable, int rounds,
                                          List<SubQuestion> subQuestions, List<Assessment> assessments,
                                          List<EvidenceHit> eligible, List<EvidenceHit> currentEvidence,
                                          boolean degraded, String degradationReason,
                                          boolean generationUnavailable, boolean generationRefused,
                                          boolean verificationFailed, String answer,
                                          String answerDraft, List<EvidenceHit> citations,
                                          String refusalDetail) {
        if (escalated) {
            return new ReasoningResult(ReasoningOutcome.ESCALATED, RefusalReason.OUT_OF_SCOPE,
                    null, rounds, List.of(), List.of(), List.of(), null, null, false, null);
        }
        if (reflectionUnavailable) {
            String reason = degradationReason == null || degradationReason.isBlank()
                    ? DegradationReason.REFLECTION_CONTRACT_VIOLATION.name()
                    : degradationReason;
            return new ReasoningResult(ReasoningOutcome.REFUSED,
                    RefusalReason.REFLECTION_UNAVAILABLE, null, rounds, subQuestions, List.of(),
                    List.of(), null, null, true, reason);
        }
        if (generationUnavailable) {
            String reason = degradationReason == null || degradationReason.isBlank()
                    ? DegradationReason.GENERATION_CONTRACT_VIOLATION.name()
                    : degradationReason;
            return new ReasoningResult(ReasoningOutcome.REFUSED,
                    RefusalReason.GENERATION_UNAVAILABLE, null, rounds, subQuestions, assessments,
                    List.of(), null, null, true, reason);
        }
        String reason = requiredDegradationReason(degraded, degradationReason);
        if (generationRefused) {
            return new ReasoningResult(ReasoningOutcome.REFUSED, RefusalReason.GENERATION_REFUSED,
                    requiredRefusalDetail(refusalDetail), rounds, subQuestions, assessments,
                    List.of(), null, null, degraded, reason);
        }
        if (verificationFailed) {
            if (answerDraft == null || answerDraft.isBlank()) {
                throw new IllegalStateException(
                        "A verification failure is missing the rejected answer draft");
            }
            return new ReasoningResult(ReasoningOutcome.REFUSED,
                    RefusalReason.VERIFICATION_FAILED, requiredRefusalDetail(refusalDetail),
                    rounds, subQuestions, assessments, List.of(), null, answerDraft, degraded,
                    reason);
        }
        if (answer != null && !answer.isBlank() && !citations.isEmpty()
                && AnswerEligibility.ready(assessments, eligible, currentEvidence, scope)) {
            return new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, null, rounds,
                    subQuestions, assessments, citations, answer, null, degraded, reason);
        }
        if (AnswerEligibility.hasConflict(assessments, currentEvidence, scope)) {
            return new ReasoningResult(ReasoningOutcome.REFUSED, RefusalReason.CONFLICT, null,
                    rounds, subQuestions, assessments, List.of(), null, null, degraded, reason);
        }
        // Unanswerable, gap at the round limit, a sufficient verdict with no citable hit, or
        // inapplicable evidence all fail closed.
        return new ReasoningResult(ReasoningOutcome.REFUSED, RefusalReason.NO_EVIDENCE, null,
                rounds, subQuestions, assessments, List.of(), null, null, degraded, reason);
    }

    private static String requiredRefusalDetail(String refusalDetail) {
        if (refusalDetail == null || refusalDetail.isBlank()) {
            throw new IllegalStateException("A refusal is missing its detail");
        }
        return refusalDetail;
    }

    private static String requiredDegradationReason(boolean degraded, String degradationReason) {
        if (!degraded) {
            return null;
        }
        if (degradationReason == null || degradationReason.isBlank()) {
            throw new IllegalStateException("A degraded run is missing its degradation reason");
        }
        return degradationReason;
    }

    private static List<EvidenceHit> currentEvidence(OverAllState state) {
        return StateAccess.<String, List<EvidenceHit>>map(
                        state, ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION)
                .values().stream()
                .flatMap(List::stream)
                .distinct()
                .toList();
    }
}
