package com.rerag.service.reasoning;

/** Why a run continued or refused with a degraded (non-user-visible) path. */
public enum DegradationReason {
    PLANNER_CONTRACT_VIOLATION,
    REFLECTION_CONTRACT_VIOLATION,
    GENERATION_CONTRACT_VIOLATION
}
