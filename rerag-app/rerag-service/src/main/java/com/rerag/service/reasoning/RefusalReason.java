package com.rerag.service.reasoning;

/**
 * Why an answer was refused or escalated. {@link #VERIFICATION_FAILED} means generation produced
 * an answer but deterministic checks (citation existence or numeric grounding) rejected it;
 * {@link #GENERATION_UNAVAILABLE} means the generator violated its output contract, so the run
 * fails closed instead of falling back to an unverified answer. An explicit generator refusal
 * marker is reported as {@link #GENERATION_REFUSED}; it is a normal, non-degraded refusal and its
 * model-provided reason is kept in {@code ReasoningResult.refusalDetail}.
 */
public enum RefusalReason {
    NO_EVIDENCE,
    CONFLICT,
    OUT_OF_SCOPE,
    REFLECTION_UNAVAILABLE,
    VERIFICATION_FAILED,
    GENERATION_UNAVAILABLE,
    GENERATION_REFUSED
}
