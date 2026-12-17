package com.rerag.service.reasoning.model;

import java.util.List;

/**
 * Structured output of the query planner. Applicability dimensions and {@code asOf} are
 * deliberately absent: the server scope owns them and the adapter must not let the model widen
 * them. {@code productCode} survives only as the legacy fallback when the scope has no product
 * dimension.
 */
public record PlanResponse(List<PlannedSubQuestion> subQuestions) {

    /** One planned sub-question and the retrieval text the planner proposes. */
    public record PlannedSubQuestion(String id, String text, String searchQuestion,
                                     String productCode) {
    }
}
