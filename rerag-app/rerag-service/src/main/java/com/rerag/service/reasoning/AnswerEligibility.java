package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;

/**
 * The deterministic gate that must pass before the graph may generate an answer: every
 * sub-question is sufficient, at least one eligible hit exists, every eligible hit is applicable
 * to the server scope, and neither the assessments nor the cross-sub-question evidence report a
 * conflict. The same gate decides the fallback outcome in {@link FinalizeNode}, so routing and
 * finalisation cannot drift apart.
 */
final class AnswerEligibility {

    private AnswerEligibility() {
    }

    static boolean ready(List<Assessment> assessments, List<EvidenceHit> eligible,
                         List<EvidenceHit> currentEvidence, RequestScope scope) {
        if (assessments.isEmpty()
                || !assessments.stream().allMatch(Assessment.Sufficient.class::isInstance)) {
            return false;
        }
        if (eligible.isEmpty()) {
            return false;
        }
        if (!eligible.stream().allMatch(hit -> EvidenceApplicability.appliesToScope(hit, scope))) {
            return false;
        }
        return !hasConflict(assessments, currentEvidence, scope);
    }

    static boolean hasConflict(List<Assessment> assessments, List<EvidenceHit> currentEvidence,
                               RequestScope scope) {
        return assessments.stream().anyMatch(Assessment.Conflict.class::isInstance)
                || ConflictDetector.findConflict(currentEvidence, scope).isPresent();
    }
}
