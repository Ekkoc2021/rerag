package com.rerag.service.retrieval;

/**
 * How much authority a piece of evidence carries. Official documents may answer on their own and
 * may contradict each other, which is a refusal. Experience notes do not participate in conflict
 * detection and cannot be the sole basis for an answer when official evidence is available.
 */
public enum TrustLevel {
    OFFICIAL,
    EXPERIENCE
}
