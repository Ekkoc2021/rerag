package com.rerag.service.eval;

/** Evaluation-level outcome: the graph outcome plus a per-case failure bucket. */
public enum EvalOutcome {
    ANSWER_READY,
    REFUSED,
    ESCALATED,
    /** The reasoning run threw; the case failed without aborting the rest of the run. */
    ERROR
}
