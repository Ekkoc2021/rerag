package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceQuery;
import java.util.List;

/**
 * Turns one question and its server-resolved scope into sub-questions with retrieval criteria.
 * {@code supplementalCriteria} is empty for the first round and carries the assessor's requested
 * criteria on a retry. Implementations must not widen the supplied scope. Sub-question IDs must
 * be unique within one plan; a duplicate ID is a contract violation and is rejected with
 * {@link IllegalArgumentException} instead of silently overwriting evidence.
 */
public interface QueryPlanner {

    List<SubQuestion> plan(String question, RequestScope scope,
                           List<EvidenceQuery.Request> supplementalCriteria);
}
