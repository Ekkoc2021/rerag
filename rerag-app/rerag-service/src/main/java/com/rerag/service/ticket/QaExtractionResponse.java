package com.rerag.service.ticket;

/**
 * Structured output of the QA extraction prompt: strict JSON with either extracted fields and a
 * confidence, or an explicit skip flag with a reason. Wrapper types double as presence checks so a
 * missing confidence or skip flag can be rejected instead of silently defaulting. {@code skip} is
 * kept as {@link Object} so Jackson cannot coerce a string, number or object into a boolean; the
 * adapter requires an actual JSON boolean.
 */
public record QaExtractionResponse(String question, String cause, String solution,
                                   Double confidence, Object skip, String reason) {
}
