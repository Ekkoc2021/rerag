package com.rerag.service.reasoning;

/** Shared retrieval defaults used by the planner and orchestration fallbacks. */
public final class RetrievalDefaults {

    /** Default number of hits requested when no existing criteria limit is being preserved. */
    public static final int DEFAULT_LIMIT = 5;

    private RetrievalDefaults() {
    }
}
