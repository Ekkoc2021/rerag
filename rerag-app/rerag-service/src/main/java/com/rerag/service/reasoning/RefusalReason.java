package com.rerag.service.reasoning;

/**
 * Why an answer was refused or escalated. Verification failure is intentionally absent until a
 * generation/verification slice can produce it.
 */
public enum RefusalReason {
    NO_EVIDENCE,
    CONFLICT,
    OUT_OF_SCOPE,
    REFLECTION_UNAVAILABLE
}
