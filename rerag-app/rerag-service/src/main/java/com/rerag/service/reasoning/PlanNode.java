package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.rerag.service.retrieval.Dimensions;
import com.rerag.service.retrieval.EvidenceQuery;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Produces (or re-produces after a gap) the sub-questions for the next retrieval round. On a
 * retry it forwards exactly the criteria the assessor asked for.
 *
 * <p>A planner contract violation (malformed output, empty plan, duplicate ids) is degraded inside
 * the orchestration layer. On the first round the node searches with the original question under
 * the server scope; on a retry it reuses the gap criteria just collected by the assessor. Either
 * way it marks the run degraded, so the caller does not see a failed plan. A model invocation
 * failure is not caught and propagates.
 */
final class PlanNode implements NodeAction {

    private static final String FALLBACK_ID = "original-question";
    private static final String GAP_FALLBACK_ID_PREFIX = "gap-fallback-";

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
        try {
            List<SubQuestion> plan = validatedPlan(planner.plan(question, scope, supplemental));
            return Map.of(ReasoningStateKeys.SUB_QUESTIONS, plan);
        } catch (LlmResponseException e) {
            return Map.of(
                    ReasoningStateKeys.SUB_QUESTIONS, fallbackPlan(question, scope, supplemental),
                    ReasoningStateKeys.DEGRADED, true,
                    ReasoningStateKeys.DEGRADATION_REASON,
                    DegradationReason.PLANNER_CONTRACT_VIOLATION.name());
        }
    }

    /**
     * On the first round there is no gap to reuse, so the original question is the only safe
     * fallback. On a retry the assessor has already told us what is missing: use those criteria
     * instead of discarding the gap and repeating the original question.
     */
    private static List<SubQuestion> fallbackPlan(String question, RequestScope scope,
                                                  List<EvidenceQuery.Request> supplemental) {
        if (supplemental.isEmpty()) {
            return List.of(fallback(question, scope));
        }
        List<SubQuestion> plan = new ArrayList<>(supplemental.size());
        int index = 1;
        for (EvidenceQuery.Request gap : supplemental) {
            Map<String, String> dimensions = new LinkedHashMap<>(scope.dimensions());
            if (!dimensions.containsKey(Dimensions.PRODUCT)
                    && scope.allowsDimension(Dimensions.PRODUCT)
                    && gap.dimensions().containsKey(Dimensions.PRODUCT)) {
                dimensions.put(Dimensions.PRODUCT, gap.dimensions().get(Dimensions.PRODUCT));
            }
            plan.add(new SubQuestion(GAP_FALLBACK_ID_PREFIX + index++, gap.question(),
                    new EvidenceQuery.Request(gap.question(), Dimensions.of(dimensions),
                            scope.asOf(), gap.limit())));
        }
        return List.copyOf(plan);
    }

    private static List<SubQuestion> validatedPlan(List<SubQuestion> planned) {
        if (planned == null) {
            throw new LlmResponseException("Query planner returned a null plan");
        }
        for (SubQuestion subQuestion : planned) {
            if (subQuestion == null) {
                throw new LlmResponseException("Query planner returned a null sub-question");
            }
        }
        List<SubQuestion> plan = List.copyOf(planned);
        if (plan.isEmpty()) {
            throw new LlmResponseException("Query planner returned an empty plan");
        }
        requireUniqueIds(plan);
        return plan;
    }

    private static void requireUniqueIds(List<SubQuestion> plan) {
        Set<String> ids = new HashSet<>();
        for (SubQuestion subQuestion : plan) {
            if (!ids.add(subQuestion.id())) {
                throw new LlmResponseException(
                        "Query planner returned duplicate sub-question id: " + subQuestion.id());
            }
        }
    }

    private static SubQuestion fallback(String question, RequestScope scope) {
        return new SubQuestion(FALLBACK_ID, question, new EvidenceQuery.Request(
                question, scope.dimensions(), scope.asOf(), RetrievalDefaults.DEFAULT_LIMIT));
    }
}
