package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;
import java.util.Map;

/**
 * Applies {@link AnswerVerifier} to the generated draft. A violation keeps the draft for audit and
 * marks the run failed; the draft is never promoted to an answer. A passing draft becomes the
 * answer, its citations are narrowed to the evidence the answer's markers actually used in
 * eligible-evidence order, and the working draft is cleared so the trace does not retain a second
 * copy of the answer.
 */
final class VerifyNode implements NodeAction {

    @Override
    public Map<String, Object> apply(OverAllState state) {
        if (state.value(ReasoningStateKeys.GENERATION_UNAVAILABLE, false)
                || state.value(ReasoningStateKeys.GENERATION_REFUSED, false)) {
            return Map.of();
        }
        String draft = state.value(ReasoningStateKeys.ANSWER_DRAFT, "");
        List<EvidenceHit> declared = StateAccess.list(state, ReasoningStateKeys.CITATIONS);
        List<EvidenceHit> eligible = StateAccess.list(state, ReasoningStateKeys.ELIGIBLE_EVIDENCE);
        AnswerVerifier.Verification verification =
                AnswerVerifier.verify(draft, declared, eligible);
        if (!verification.verified()) {
            return Map.of(
                    ReasoningStateKeys.VERIFICATION_FAILED, true,
                    ReasoningStateKeys.REFUSAL_DETAIL,
                    verification.violation().orElse("verification failed"));
        }
        return Map.of(
                ReasoningStateKeys.ANSWER, draft,
                ReasoningStateKeys.ANSWER_DRAFT, "",
                ReasoningStateKeys.CITATIONS, verification.citations());
    }
}
