package com.rerag.service.retrieval;

/**
 * How much authority a piece of evidence carries. Official documents may answer on their own and
 * may contradict each other, which is a refusal. Experience notes cannot be the sole basis for an
 * answer when official evidence is available. A model-declared conflict may be experience versus
 * experience when both notes have equal authority; the deterministic conflict detector only
 * considers official evidence.
 */
public enum TrustLevel {
    OFFICIAL,
    EXPERIENCE
}
