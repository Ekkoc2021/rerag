package com.rerag.service.retrieval;

/** Result of publishing one chunk version, used to decide whether a failed batch may roll it back. */
public enum UpsertOutcome {
    CREATED,
    REPLACED,
    UNCHANGED
}
