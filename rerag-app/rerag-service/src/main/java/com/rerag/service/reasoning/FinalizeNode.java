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
 * disguised as missing evidence. As a last guard the current per-sub-question evidence is re-checked
 * deterministically, so a conflict spread across sub-questions or an inapplicable citation cannot
 * slip into {@code ANSWER_READY}. Only the most recent round of each sub-question counts; evidence
 * replaced by a re-plan is not part of the current answer and cannot create a conflict. Degraded
 * runs keep their reason in the result and graph state.
 */
final class FinalizeNode implements NodeAction {

    @Override
    public Map<String, Object> apply(OverAllState state) {
        RequestScope scope = state.value(ReasoningStateKeys.SCOPE, RequestScope.class)
                .orElseThrow(() -> new IllegalStateException("Reasoning scope is missing"));
        boolean escalated = state.value(ReasoningStateKeys.ESCALATED, false);
        boolean reflectionUnavailable = state.value(ReasoningStateKeys.REFLECTION_UNAVAILABLE, false);
        boolean degraded = state.value(ReasoningStateKeys.DEGRADED, false);
        String degradationReason = state.value(ReasoningStateKeys.DEGRADATION_REASON, "");
        int rounds = state.value(ReasoningStateKeys.ROUND, 0);
        List<SubQuestion> subQuestions = StateAccess.list(state, ReasoningStateKeys.SUB_QUESTIONS);
        List<Assessment> assessments = StateAccess.list(state, ReasoningStateKeys.ASSESSMENTS);
        List<EvidenceHit> eligible = StateAccess.list(state, ReasoningStateKeys.ELIGIBLE_EVIDENCE);
        List<EvidenceHit> currentEvidence = currentEvidence(state);

        ReasoningResult result = decide(scope, escalated, reflectionUnavailable, rounds,
                subQuestions, assessments, eligible, currentEvidence, degraded, degradationReason);
        Map<String, Object> update = new LinkedHashMap<>();
        // The graph state serializes top-level enum values as [type, name]; keep stable names in
        // state and the typed enums in ReasoningResult.
        update.put(ReasoningStateKeys.OUTCOME, result.outcome().name());
        update.put(ReasoningStateKeys.ELIGIBLE_EVIDENCE, result.evidence());
        update.put(ReasoningStateKeys.DEGRADED, result.degraded());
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
                                          boolean degraded, String degradationReason) {
        if (escalated) {
            return new ReasoningResult(ReasoningOutcome.ESCALATED, RefusalReason.OUT_OF_SCOPE, rounds,
                    List.of(), List.of(), List.of(), false, null);
        }
        if (reflectionUnavailable) {
            String reason = degradationReason == null || degradationReason.isBlank()
                    ? DegradationReason.REFLECTION_CONTRACT_VIOLATION.name()
                    : degradationReason;
            return new ReasoningResult(ReasoningOutcome.REFUSED,
                    RefusalReason.REFLECTION_UNAVAILABLE, rounds, subQuestions, List.of(),
                    List.of(), true, reason);
        }
        String reason = requiredDegradationReason(degraded, degradationReason);
        if (hasConflict(assessments, currentEvidence, scope)) {
            return new ReasoningResult(ReasoningOutcome.REFUSED, RefusalReason.CONFLICT, rounds,
                    subQuestions, assessments, List.of(), degraded, reason);
        }
        boolean allSufficient = !assessments.isEmpty()
                && assessments.stream().allMatch(Assessment.Sufficient.class::isInstance);
        boolean allApplicable = eligible.stream()
                .allMatch(hit -> EvidenceApplicability.appliesToScope(hit, scope));
        if (allSufficient && !eligible.isEmpty() && allApplicable) {
            return new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, rounds,
                    subQuestions, assessments, eligible, degraded, reason);
        }
        // Unanswerable, gap at the round limit, a sufficient verdict with no citable hit, or
        // inapplicable evidence all fail closed.
        return new ReasoningResult(ReasoningOutcome.REFUSED, RefusalReason.NO_EVIDENCE, rounds,
                subQuestions, assessments, List.of(), degraded, reason);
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

    private static boolean hasConflict(List<Assessment> assessments, List<EvidenceHit> currentEvidence,
                                       RequestScope scope) {
        return assessments.stream().anyMatch(Assessment.Conflict.class::isInstance)
                || ConflictDetector.findConflict(currentEvidence, scope).isPresent();
    }
}
