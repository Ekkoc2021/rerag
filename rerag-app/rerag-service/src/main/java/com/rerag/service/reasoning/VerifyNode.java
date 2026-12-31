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
    private final GroundedGeneration grounded;

    VerifyNode() { this(null); }

    VerifyNode(AnswerGenerator generator) {
        this.grounded=generator instanceof GroundedGeneration quoted ? quoted : null;
    }


    @Override
    public Map<String, Object> apply(OverAllState state) {
        if (state.value(ReasoningStateKeys.GENERATION_UNAVAILABLE, false)
                || state.value(ReasoningStateKeys.GENERATION_REFUSED, false)) {
            return Map.of();
        }
        String draft = state.value(ReasoningStateKeys.ANSWER_DRAFT, "");
        List<EvidenceHit> declared = StateAccess.list(state, ReasoningStateKeys.CITATIONS);
        List<EvidenceHit> eligible = StateAccess.list(state, ReasoningStateKeys.ELIGIBLE_EVIDENCE);
        boolean course = state.value(ReasoningStateKeys.SCOPE, RequestScope.class)
                .map(RequestScope::courseOnly).orElse(false);
        AnswerVerifier.Verification verification =
                grounded==null ? AnswerVerifier.verify(draft, declared, eligible, course)
                        : grounded.verify(draft,declared,eligible);
        if (!verification.verified()) {
            return Map.of(
                    ReasoningStateKeys.VERIFICATION_FAILED, true,
                    ReasoningStateKeys.REFUSAL_DETAIL,
                    verification.violation().orElse("verification failed"));
        }
        List<Assessment> assessments = StateAccess.list(state, ReasoningStateKeys.ASSESSMENTS);
        if (course && !coversEveryPart(verification.citations(), assessments)) {
            return Map.of(ReasoningStateKeys.VERIFICATION_FAILED, true,
                    ReasoningStateKeys.REFUSAL_DETAIL, "citation missing for a course sub-question");
        }
        if (course && CourseConfigValue.requested(state.value(ReasoningStateKeys.QUESTION, ""))
                && !CourseConfigValue.supported(draft, verification.citations())) {
            return Map.of(ReasoningStateKeys.VERIFICATION_FAILED, true,
                    ReasoningStateKeys.REFUSAL_DETAIL, "configuration assignment not supported");
        }
        return Map.of(
                ReasoningStateKeys.ANSWER, grounded==null ? draft : GroundedGeneration.render(draft),
                ReasoningStateKeys.ANSWER_DRAFT, "",
                ReasoningStateKeys.CITATIONS, verification.citations());
    }

    static boolean coversEveryPart(List<EvidenceHit> cited, List<Assessment> assessments) {
        return assessments.stream().allMatch(a -> a instanceof Assessment.Sufficient sufficient
                && sufficient.supportingEvidence().stream().anyMatch(cited::contains));
    }
}
