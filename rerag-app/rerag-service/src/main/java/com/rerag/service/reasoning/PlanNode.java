package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.rerag.service.retrieval.EvidenceQuery;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Produces (or re-produces after a gap) the sub-questions for the next retrieval round. On a
 * retry it forwards exactly the criteria the assessor asked for. A plan with duplicate
 * sub-question IDs violates the planner contract and is rejected instead of letting one
 * sub-question silently overwrite another's evidence.
 */
final class PlanNode implements NodeAction {

    private final QueryPlanner planner;

    PlanNode(QueryPlanner planner) {
        this.planner = Objects.requireNonNull(planner, "planner");
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        String question = state.value(ReasoningStateKeys.QUESTION, "");
        RequestScope scope = state.value(ReasoningStateKeys.SCOPE, RequestScope.class)
                .orElseThrow(() -> new IllegalStateException("Reasoning scope is missing"));
        List<EvidenceQuery.Request> supplemental = StateAccess.list(state, ReasoningStateKeys.ASSESSMENTS)
                .stream()
                .filter(Assessment.Gap.class::isInstance)
                .map(assessment -> ((Assessment.Gap) assessment).newCriteria())
                .toList();
        List<SubQuestion> plan = List.copyOf(Objects.requireNonNull(
                planner.plan(question, scope, supplemental), "planner returned null"));
        requireUniqueIds(plan);
        return Map.of(ReasoningStateKeys.SUB_QUESTIONS, plan);
    }

    private static void requireUniqueIds(List<SubQuestion> plan) {
        Set<String> ids = new HashSet<>();
        for (SubQuestion subQuestion : plan) {
            if (!ids.add(subQuestion.id())) {
                throw new IllegalArgumentException(
                        "Query planner returned duplicate sub-question id: " + subQuestion.id());
            }
        }
    }
}
