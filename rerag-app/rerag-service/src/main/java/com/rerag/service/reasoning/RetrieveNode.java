package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Runs every planned sub-question through the retrieval port. Server-resolved scope always wins
 * for region, channel and applicability time; product comes from scope when present and only
 * falls back to the planner's product when scope has none. Per-sub-question results are stored
 * for citation isolation, while the accumulated list remains the reflection input and trace.
 * Retrieval exceptions propagate; they are not converted into a refusal.
 */
final class RetrieveNode implements NodeAction {

    private final EvidenceRetriever retriever;

    RetrieveNode(EvidenceRetriever retriever) {
        this.retriever = Objects.requireNonNull(retriever, "retriever");
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        RequestScope scope = state.value(ReasoningStateKeys.SCOPE, RequestScope.class)
                .orElseThrow(() -> new IllegalStateException("Reasoning scope is missing"));
        List<SubQuestion> subQuestions = StateAccess.list(state, ReasoningStateKeys.SUB_QUESTIONS);
        int round = state.value(ReasoningStateKeys.ROUND, 0);
        List<EvidenceHit> accumulated = new ArrayList<>(
                StateAccess.<EvidenceHit>list(state, ReasoningStateKeys.RETRIEVED_EVIDENCE));
        Map<String, List<EvidenceHit>> bySubQuestion = new LinkedHashMap<>(
                StateAccess.<String, List<EvidenceHit>>map(state,
                        ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION));
        if (subQuestions.isEmpty()) {
            // An empty plan performs no search, so it must not consume one of the two rounds.
            return Map.of(
                    ReasoningStateKeys.ROUND, round,
                    ReasoningStateKeys.RETRIEVED_EVIDENCE, distinct(accumulated),
                    ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION, Map.copyOf(bySubQuestion));
        }
        for (SubQuestion subQuestion : subQuestions) {
            EvidenceQuery query = new EvidenceQuery(
                    effectiveRequest(subQuestion.criteria(), scope), scope.grantedSpaces());
            List<EvidenceHit> hits = distinct(Objects.requireNonNull(
                    retriever.search(query), "retriever returned null"));
            accumulated.addAll(hits);
            // Replace this sub-question's entry so a re-planned sub-question cannot cite evidence
            // gathered under its old criteria.
            bySubQuestion.put(subQuestion.id(), hits);
        }
        return Map.of(
                ReasoningStateKeys.ROUND, round + 1,
                ReasoningStateKeys.RETRIEVED_EVIDENCE, distinct(accumulated),
                ReasoningStateKeys.RETRIEVED_BY_SUB_QUESTION, Map.copyOf(bySubQuestion));
    }

    private static EvidenceQuery.Request effectiveRequest(EvidenceQuery.Request planned,
                                                          RequestScope scope) {
        String productCode = scope.productCode() != null
                ? scope.productCode() : planned.productCode();
        return new EvidenceQuery.Request(planned.question(), productCode, scope.region(),
                scope.channel(), scope.asOf(), planned.limit());
    }

    private static List<EvidenceHit> distinct(List<EvidenceHit> hits) {
        Map<EvidenceHit, EvidenceHit> unique = new LinkedHashMap<>();
        for (EvidenceHit hit : hits) {
            unique.putIfAbsent(hit, hit);
        }
        return List.copyOf(unique.values());
    }
}
