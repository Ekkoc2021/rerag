package com.rerag.service.context;

/**
 * Strict structured output of the rewrite model. Only {@code standaloneQuestion} is recognized;
 * any other model-proposed field (including dimensions) is ignored by the converter.
 */
public record QueryRewriteResponse(String standaloneQuestion) {
}
