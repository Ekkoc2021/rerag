package com.rerag.service.reasoning;

/**
 * Final disposition of one reasoning run. Generation and deterministic verification are part of
 * the online path: {@link #ANSWER_READY} means a generated draft survived citation, unit, sign and
 * numeric grounding checks, while {@link #REFUSED} covers pre-generation refusals as well as
 * generation contract failures and verification failures.
 */
public enum ReasoningOutcome {
    ANSWER_READY,
    REFUSED,
    ESCALATED
}
