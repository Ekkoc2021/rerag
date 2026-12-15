package com.rerag.service.reasoning;

/** Final disposition of one reasoning run. Generation and verification are later slices. */
public enum ReasoningOutcome {
    ANSWER_READY,
    REFUSED,
    ESCALATED
}
