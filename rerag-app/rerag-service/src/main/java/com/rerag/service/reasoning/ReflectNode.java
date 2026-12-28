package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;

/**
 * Asks the assessor about each sub-question. The assessor receives only the evidence retrieved for
 * that sub-question in the most recent round, so it cannot see or borrow another sub-question's
 * evidence. Re-planning replaces that sub-question's evidence, so an earlier round's hit cannot be
 * cited either. Citations are matched as whole {@link EvidenceHit} records (identity, text and
 * applicability metadata), and the trace keeps the canonical retrieved hit.
 *
 * <p>An empty citation from a custom assessor makes the verdict {@code Unanswerable}; the LLM
 * adapter itself treats an empty citation as a contract violation, so with the real adapter the
 * whole reflection becomes {@code REFLECTION_UNAVAILABLE}. A model-declared {@code Conflict} is
 * honored only when it cites at least two distinct hits retrieved for that sub-question and
 * applicable to the server scope, of equal authority, from different chunks, with overlapping
 * validity windows, the same dimensions and non-identical text; otherwise it is
 * treated as {@code Unanswerable}, so one hit, an inapplicable hit, a version upgrade or
 * official-plus-experience evidence cannot trigger a conflict. Deterministic official-evidence
 * conflicts are still detected here, and cross-sub-question conflicts are left to
 * {@link FinalizeNode}.
 *
 * <p>A contract violation from the assessor makes the whole reflection unavailable: the node marks
 * the run degraded and the graph refuses with {@link RefusalReason#REFLECTION_UNAVAILABLE}. Model
 * invocation failures are not caught and propagate.
 */
final class ReflectNode implements NodeAction {

    private final EvidenceAssessor assessor;
    private final boolean parallelPair;

    ReflectNode(EvidenceAssessor assessor) {
        this(assessor, false);
    }

    ReflectNode(EvidenceAssessor assessor, boolean parallelPair) {
        this.assessor = Objects.requireNonNull(assessor, "assessor");
        this.parallelPair = parallelPair;
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        RequestScope scope = state.value(ReasoningStateKeys.SCOPE, RequestScope.class)
                .orElseThrow(() -> new IllegalStateException("Reasoning scope is missing"));
        List<SubQuestion> subQuestions = StateAccess.list(state, ReasoningStateKeys.SUB_QUESTIONS);
        Map<String, List<EvidenceHit>> bySubQuestion = StateAccess.map(
                state, ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION);
        List<Assessment> assessments;
        try {
            assessments = assess(subQuestions, bySubQuestion, scope);
        } catch (LlmResponseException e) {
            // Do not log raw content, model-supplied IDs or the prompt.
            String reason = Objects.toString(e.getMessage(), "").split(":", 2)[0];
            if (reason.matches("[A-Za-z ]{1,96}")) {
                System.getLogger(ReflectNode.class.getName()).log(
                        System.Logger.Level.WARNING, "Reflection contract: " + reason);
            }
            return Map.of(
                    ReasoningStateKeys.ASSESSMENTS, List.of(),
                    ReasoningStateKeys.ELIGIBLE_EVIDENCE, List.of(),
                    ReasoningStateKeys.REFLECTION_UNAVAILABLE, true,
                    ReasoningStateKeys.DEGRADED, true,
                    ReasoningStateKeys.DEGRADATION_REASON,
                    DegradationReason.REFLECTION_CONTRACT_VIOLATION.name());
        }
        return Map.of(
                ReasoningStateKeys.ASSESSMENTS, List.copyOf(assessments),
                ReasoningStateKeys.ELIGIBLE_EVIDENCE, eligibleEvidence(assessments));
    }

    List<Assessment> assess(List<SubQuestion> questions, Map<String, List<EvidenceHit>> hits, RequestScope scope) {
        if (!parallelPair || questions.size() != 2) {
            return questions.stream().map(q -> assessOne(q, hits, scope)).toList();
        }
        // One additional in-flight call per pair. Join both before the meter is read and
        // preserve plan order even if the second model response arrives first.
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = CompletableFuture.supplyAsync(() -> assessOne(questions.getFirst(), hits, scope), executor);
            var second = CompletableFuture.supplyAsync(() -> assessOne(questions.getLast(), hits, scope), executor);
            try {
                return List.of(first.join(), second.join());
            } catch (CompletionException error) {
                // A bad response from one model must never hide a transport failure from the other.
                if (error.getCause() instanceof LlmResponseException) {
                    try {
                        second.join();
                    } catch (CompletionException other) {
                        if (other.getCause() instanceof ModelInvocationException transport) throw transport;
                    }
                }
                if (error.getCause() instanceof RuntimeException cause) throw cause;
                throw error;
            }
        }
    }

    private Assessment assessOne(SubQuestion question, Map<String, List<EvidenceHit>> hits, RequestScope scope) {
        var own = List.copyOf(hits.getOrDefault(question.id(), List.of()));
        Assessment assessed = assessor.assess(question, own, scope);
        if (assessed == null) throw new LlmResponseException("Evidence assessor returned null");
        return validate(assessed, question.id(), own, scope);
    }

    private static Assessment validate(Assessment assessment, String subQuestionId,
                                       List<EvidenceHit> ownEvidence, RequestScope scope) {
        if (assessment instanceof Assessment.Conflict conflict) {
            return validateDeclaredConflict(conflict, subQuestionId, ownEvidence, scope);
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

    private static Assessment validateDeclaredConflict(Assessment.Conflict conflict,
                                                       String subQuestionId,
                                                       List<EvidenceHit> ownEvidence,
                                                       RequestScope scope) {
        Set<EvidenceHit> canonical = new LinkedHashSet<>();
        for (EvidenceHit cited : conflict.conflictingEvidence()) {
            EvidenceHit retrieved = exactMatch(ownEvidence, cited);
            if (retrieved == null) {
                return new Assessment.Unanswerable("conflict verdict for " + subQuestionId
                        + " cited evidence not retrieved for that sub-question: " + cited.chunkId());
            }
            if (!EvidenceApplicability.appliesToScope(retrieved, scope)) {
                return new Assessment.Unanswerable("conflict verdict for " + subQuestionId
                        + " cited evidence not applicable to the request scope: " + cited.chunkId());
            }
            canonical.add(retrieved);
        }
        if (canonical.size() < 2) {
            return new Assessment.Unanswerable("conflict verdict for " + subQuestionId
                    + " requires at least two distinct applicable evidence records");
        }
        List<EvidenceHit> records = List.copyOf(canonical);
        TrustLevel authority = records.get(0).trust();
        if (records.stream().anyMatch(hit -> hit.trust() != authority)) {
            return new Assessment.Unanswerable("conflict verdict for " + subQuestionId
                    + " requires evidence of equal authority");
        }
        if (!hasConflictPair(records)) {
            return new Assessment.Unanswerable("conflict verdict for " + subQuestionId
                    + " requires a same-dimensions pair with overlapping validity,"
                    + " different chunks and different text");
        }
        return new Assessment.Conflict(records);
    }

    private static boolean hasConflictPair(List<EvidenceHit> evidence) {
        for (int left = 0; left < evidence.size(); left++) {
            for (int right = left + 1; right < evidence.size(); right++) {
                if (ConflictDetector.isConflictPair(evidence.get(left), evidence.get(right))) {
                    return true;
                }
            }
        }
        return false;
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

    static List<EvidenceHit> eligibleEvidence(List<Assessment> assessments) {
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
