package com.rerag.service.context;

/** Estimates the token cost of a text for context budgeting. */
@FunctionalInterface
public interface TokenEstimator {

    int estimate(String text);
}
