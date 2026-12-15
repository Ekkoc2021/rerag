package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Asks the assessor about each sub-question. The assessor receives the accumulated evidence from
 * all rounds as reflection input, but a {@code Sufficient} verdict may cite only evidence that the
 * same sub-question ID retrieved in the most recent round. Re-planning replaces that sub-question's
 * evidence, so an earlier round's hit cannot be cited. Citations are matched as whole
 * {@link EvidenceHit} records
 * (identity, text and applicability metadata), and the trace keeps the canonical retrieved hit.
 * An empty or unsupported citation makes the verdict {@code Unanswerable}, so one unsupported
 * sub-question fails the whole run closed instead of letting another sub-question's evidence
 * carry an answer. A citation for another region, channel or product, or one that is expired at
 * the server's applicability time, is unsupported even when the assessor said {@code Sufficient}.
 * When applicable official evidence exists for the sub-question, an experience-only citation is
 * also unsupported: official authority must be part of the answer, not overridden by experience.
 * Applicable official hits that disagree are surfaced as {@code Conflict} without asking the
 * assessor to choose a side.
 */
final class ReflectNode implements NodeAction {

    private final EvidenceAssessor assessor;

    ReflectNode(EvidenceAssessor assessor) {
        this.assessor = Objects.requireNonNull(assessor, "assessor");
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        RequestScope scope = state.value(ReasoningStateKeys.SCOPE, RequestScope.class)
                .orElseThrow(() -> new IllegalStateException("Reasoning scope is missing"));
        List<SubQuestion> subQuestions = StateAccess.list(state, ReasoningStateKeys.SUB_QUESTIONS);
        List<EvidenceHit> accumulated = StateAccess.list(state, ReasoningStateKeys.RETRIEVED_EVIDENCE);
        Map<String, List<EvidenceHit>> bySubQuestion = StateAccess.map(
                state, ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION);
        List<Assessment> assessments = new ArrayList<>();
        for (SubQuestion subQuestion : subQuestions) {
            Assessment assessed = Objects.requireNonNull(
                    assessor.assess(subQuestion, List.copyOf(accumulated)), "assessor returned null");
            List<EvidenceHit> ownEvidence = bySubQuestion.getOrDefault(subQuestion.id(), List.of());
            assessments.add(validate(assessed, subQuestion.id(), ownEvidence, scope));
        }
        return Map.of(
                ReasoningStateKeys.ASSESSMENTS, List.copyOf(assessments),
                ReasoningStateKeys.ELIGIBLE_EVIDENCE, eligibleEvidence(assessments));
    }

    private static Assessment validate(Assessment assessment, String subQuestionId,
                                       List<EvidenceHit> ownEvidence, RequestScope scope) {
        if (assessment instanceof Assessment.Conflict) {
            return assessment;
        }
        Optional<List<EvidenceHit>> conflict = ConflictDetector.findConflict(ownEvidence, scope);
        if (conflict.isPresent()) {
            return new Assessment.Conflict(conflict.get());
        }
        if (!(assessment instanceof Assessment.Sufficient sufficient)) {
            return assessment;
        }
        if (sufficient.supportingEvidence().isEmpty()) {
            return new Assessment.Unanswerable(
                    "sufficient verdict for " + subQuestionId + " cited no retrieved evidence");
        }
        Set<EvidenceHit> canonical = new LinkedHashSet<>();
        for (EvidenceHit cited : sufficient.supportingEvidence()) {
            EvidenceHit retrieved = exactMatch(ownEvidence, cited);
            if (retrieved == null) {
                return new Assessment.Unanswerable("sufficient verdict for " + subQuestionId
                        + " cited evidence not retrieved for that sub-question: " + cited.chunkId());
            }
            if (!EvidenceApplicability.appliesToScope(retrieved, scope)) {
                return new Assessment.Unanswerable("sufficient verdict for " + subQuestionId
                        + " cited evidence not applicable to the request scope: " + cited.chunkId());
            }
            canonical.add(retrieved);
        }
        if (hasApplicableOfficial(ownEvidence, scope) && hasNoOfficial(canonical)) {
            return new Assessment.Unanswerable("sufficient verdict for " + subQuestionId
                    + " cited only experience evidence while official evidence is available");
        }
        return new Assessment.Sufficient(List.copyOf(canonical));
    }

    private static boolean hasApplicableOfficial(List<EvidenceHit> ownEvidence, RequestScope scope) {
        return ownEvidence.stream()
                .anyMatch(hit -> hit.trust() == TrustLevel.OFFICIAL
                        && EvidenceApplicability.appliesToScope(hit, scope));
    }

    private static boolean hasNoOfficial(Set<EvidenceHit> canonical) {
        return canonical.stream().noneMatch(hit -> hit.trust() == TrustLevel.OFFICIAL);
    }

    private static EvidenceHit exactMatch(List<EvidenceHit> ownEvidence, EvidenceHit cited) {
        for (EvidenceHit retrieved : ownEvidence) {
            if (retrieved.equals(cited)) {
                return retrieved;
            }
        }
        return null;
    }

    private static List<EvidenceHit> eligibleEvidence(List<Assessment> assessments) {
        if (assessments.isEmpty()
                || !assessments.stream().allMatch(Assessment.Sufficient.class::isInstance)) {
            return List.of();
        }
        Set<EvidenceHit> eligible = new LinkedHashSet<>();
        for (Assessment assessment : assessments) {
            eligible.addAll(((Assessment.Sufficient) assessment).supportingEvidence());
        }
        return List.copyOf(eligible);
    }
}
