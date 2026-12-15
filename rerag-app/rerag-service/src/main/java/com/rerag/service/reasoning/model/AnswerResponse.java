package com.rerag.service.reasoning.model;

import java.util.List;

/**
 * Structured output of the answer generator. Evidence is exposed as opaque references
 * {@code e1..eN} assigned by the adapter; {@code refused=true} is the explicit marker meaning the
 * supplied evidence cannot answer the question.
 */
public record AnswerResponse(String answer, List<String> evidenceIds, Boolean refused, String reason) {
}
