package com.rerag.service.reasoning.model;

import java.util.List;

/**
 * Structured output of the query planner. Applicability dimensions and {@code asOf} are
 * deliberately absent: the server scope owns them and the adapter must not let the model widen
 * them.
 */
public record PlanResponse(List<PlannedSubQuestion> subQuestions) {

    /** One planned sub-question and the retrieval text the planner proposes. */
    public record PlannedSubQuestion(String id, String text, String searchQuestion,
                                     String documentId) {
        public PlannedSubQuestion(String id, String text, String searchQuestion) {
            this(id, text, searchQuestion, null);
        }
    }
}
