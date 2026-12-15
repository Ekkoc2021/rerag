package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceQuery;
import java.util.List;

/**
 * Turns one question and its server-resolved scope into sub-questions with retrieval criteria.
 * {@code supplementalCriteria} is empty for the first round and carries the assessor's requested
 * criteria on a retry. Implementations must not widen the supplied scope. Sub-question IDs must
 * be unique within one plan; an empty plan, duplicate ID or other contract violation is rejected
 * with {@link LlmResponseException} instead of silently overwriting evidence. The orchestration
 * layer may degrade such a rejection: the first round falls back to the original question, while a
 * retry falls back to the gap criteria supplied by the assessor.
 */
public interface QueryPlanner {

    List<SubQuestion> plan(String question, RequestScope scope,
                           List<EvidenceQuery.Request> supplementalCriteria);
}
