package com.rerag.service.reasoning.model;

import java.util.List;

/**
 * Structured output of the evidence assessor. Each request exposes evidence as opaque references
 * {@code e1..eN} assigned by the adapter in a stable order; the model returns those references and
 * the adapter maps them back to the real {@code chunkId@documentVersion} hits. Dimensions stay
 * server-owned and are never proposed by the model.
 */
public record AssessmentResponse(String verdict, List<String> evidenceIds, String reason,
                                 NewCriteria newCriteria) {

    /** Criteria the assessor asks the planner to use for the next retrieval round. */
    public record NewCriteria(String searchQuestion) {
    }
}
