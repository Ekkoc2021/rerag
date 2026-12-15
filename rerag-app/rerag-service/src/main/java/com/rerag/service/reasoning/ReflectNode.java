package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.rerag.service.retrieval.EvidenceHit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Asks the assessor about each sub-question. The assessor receives the accumulated evidence from
 * all rounds as reflection input, but a {@code Sufficient} verdict may cite only evidence that
 * the same sub-question retrieved. Citations are matched as whole {@link EvidenceHit} records
 * (chunk ID, version, source anchor and text), and the trace keeps the canonical retrieved hit.
 * An empty or unsupported citation makes the verdict {@code Unanswerable}, so one unsupported
 * sub-question fails the whole run closed instead of letting another sub-question's evidence
 * carry an answer.
 */
final class ReflectNode implements NodeAction {

    private final EvidenceAssessor assessor;

    ReflectNode(EvidenceAssessor assessor) {
        this.assessor = Objects.requireNonNull(assessor, "assessor");
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        List<SubQuestion> subQuestions = StateAccess.list(state, ReasoningStateKeys.SUB_QUESTIONS);
        List<EvidenceHit> accumulated = StateAccess.list(state, ReasoningStateKeys.RETRIEVED_EVIDENCE);
        Map<String, List<EvidenceHit>> bySubQuestion = StateAccess.map(
                state, ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION);
        List<Assessment> assessments = new ArrayList<>();
        for (SubQuestion subQuestion : subQuestions) {
            Assessment assessed = Objects.requireNonNull(
                    assessor.assess(subQuestion, List.copyOf(accumulated)), "assessor returned null");
            List<EvidenceHit> ownEvidence = bySubQuestion.getOrDefault(subQuestion.id(), List.of());
            assessments.add(validate(assessed, subQuestion.id(), ownEvidence));
        }
        return Map.of(
                ReasoningStateKeys.ASSESSMENTS, List.copyOf(assessments),
                ReasoningStateKeys.ELIGIBLE_EVIDENCE, eligibleEvidence(assessments));
    }

    private static Assessment validate(Assessment assessment, String subQuestionId,
                                       List<EvidenceHit> ownEvidence) {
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
            canonical.add(retrieved);
        }
        return new Assessment.Sufficient(List.copyOf(canonical));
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
