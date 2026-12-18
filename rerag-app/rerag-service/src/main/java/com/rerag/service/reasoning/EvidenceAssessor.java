package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import java.util.List;

/**
 * Decides whether the retrieved evidence supports one sub-question. The evidence list contains only
 * the hits retrieved for that sub-question in the most recent round, so an assessment cannot borrow
 * another sub-question's evidence. This is the semantic judgement boundary: deterministic scope,
 * dimension and validity filtering already happened in the retriever and must not be relaxed here.
 * A contract violation is reported as {@link LlmResponseException}; an invocation/transport
 * failure is reported as {@link ModelInvocationException}.
 */
public interface EvidenceAssessor {

    Assessment assess(SubQuestion subQuestion, List<EvidenceHit> evidence);

    /**
     * Scope-aware overload used by the graph so adapters can respect the schema-derived allowed
     * dimensions. Custom two-argument implementations keep working through this default.
     */
    default Assessment assess(SubQuestion subQuestion, List<EvidenceHit> evidence,
                              RequestScope scope) {
        return assess(subQuestion, evidence);
    }
}
