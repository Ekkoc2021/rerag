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
 */
final class FinalizeNode implements NodeAction {

    @Override
    public Map<String, Object> apply(OverAllState state) {
        boolean escalated = state.value(ReasoningStateKeys.ESCALATED, false);
        int rounds = state.value(ReasoningStateKeys.ROUND, 0);
        List<SubQuestion> subQuestions = StateAccess.list(state, ReasoningStateKeys.SUB_QUESTIONS);
        List<Assessment> assessments = StateAccess.list(state, ReasoningStateKeys.ASSESSMENTS);
        List<EvidenceHit> eligible = StateAccess.list(state, ReasoningStateKeys.ELIGIBLE_EVIDENCE);

        ReasoningResult result = decide(escalated, rounds, subQuestions, assessments, eligible);
        Map<String, Object> update = new LinkedHashMap<>();
        // The graph state serializes top-level enum values as [type, name]; keep stable names in
        // state and the typed enums in ReasoningResult.
        update.put(ReasoningStateKeys.OUTCOME, result.outcome().name());
        update.put(ReasoningStateKeys.ELIGIBLE_EVIDENCE, result.evidence());
        update.put(ReasoningStateKeys.RESULT, result);
        if (result.refusalReason() != null) {
            update.put(ReasoningStateKeys.REFUSAL_REASON, result.refusalReason().name());
        }
        return update;
    }

    private static ReasoningResult decide(boolean escalated, int rounds, List<SubQuestion> subQuestions,
                                          List<Assessment> assessments, List<EvidenceHit> eligible) {
        if (escalated) {
            return new ReasoningResult(ReasoningOutcome.ESCALATED, RefusalReason.OUT_OF_SCOPE, rounds,
                    List.of(), List.of(), List.of());
        }
        if (assessments.stream().anyMatch(Assessment.Conflict.class::isInstance)) {
            return new ReasoningResult(ReasoningOutcome.REFUSED, RefusalReason.CONFLICT, rounds,
                    subQuestions, assessments, List.of());
        }
        boolean allSufficient = !assessments.isEmpty()
                && assessments.stream().allMatch(Assessment.Sufficient.class::isInstance);
        if (allSufficient && !eligible.isEmpty()) {
            return new ReasoningResult(ReasoningOutcome.ANSWER_READY, null, rounds,
                    subQuestions, assessments, eligible);
        }
        // Unanswerable, gap at the round limit, an empty plan, or a sufficient verdict with no
        // citable hit all fail closed.
        return new ReasoningResult(ReasoningOutcome.REFUSED, RefusalReason.NO_EVIDENCE, rounds,
                subQuestions, assessments, List.of());
    }
}
