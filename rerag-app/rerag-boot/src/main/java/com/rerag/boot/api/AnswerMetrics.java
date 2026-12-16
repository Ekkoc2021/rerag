package com.rerag.boot.api;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;

/**
 * Basic answer-path metrics. A {@code null} registry disables collection, and every registry call
 * is fail-open: a broken metrics backend must never change the answer outcome.
 *
 * <p>{@code rerag.answers.total} counts every request that enters the answer path, including
 * failures. {@code rerag.answers.refused} is tagged with the stable refusal reason and covers both
 * {@code REFUSED} and {@code ESCALATED} outcomes (an escalation carries {@code OUT_OF_SCOPE}).
 * {@code rerag.answers.errors} counts requests that ended with an unexpected exception, while
 * {@code rerag.answers.unauthorized} counts 403s so a bad identity does not look like a system
 * error. {@code rerag.traces.failed} counts trace-store write failures. The duration timer records
 * the same {@link Duration} instance that is stored on the trace.
 */
final class AnswerMetrics {

    static final String ANSWERS_TOTAL = "rerag.answers.total";
    static final String ANSWERS_CACHED = "rerag.answers.cached";
    static final String ANSWERS_REFUSED = "rerag.answers.refused";
    static final String ANSWERS_DEGRADED = "rerag.answers.degraded";
    static final String ANSWERS_ERRORS = "rerag.answers.errors";
    static final String ANSWERS_UNAUTHORIZED = "rerag.answers.unauthorized";
    static final String ANSWERS_DURATION = "rerag.answers.duration";
    static final String TRACES_FAILED = "rerag.traces.failed";

    private final MeterRegistry registry;

    AnswerMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** Metrics that never touch a registry, for callers that do not wire one. */
    static AnswerMetrics disabled() {
        return new AnswerMetrics(null);
    }

    void answerStarted() {
        increment(ANSWERS_TOTAL);
    }

    void answerRecorded(AnswerResponse response) {
        if (response.cached()) {
            increment(ANSWERS_CACHED);
        }
        if (response.refusalReason() != null) {
            increment(ANSWERS_REFUSED, response.refusalReason());
        }
        if (response.degraded()) {
            increment(ANSWERS_DEGRADED);
        }
    }

    void answerFailed() {
        increment(ANSWERS_ERRORS);
    }

    void unauthorized() {
        increment(ANSWERS_UNAUTHORIZED);
    }

    void traceSaveFailed() {
        increment(TRACES_FAILED);
    }

    void answerDuration(Duration duration) {
        if (registry == null) {
            return;
        }
        try {
            registry.timer(ANSWERS_DURATION).record(duration);
        } catch (RuntimeException ignored) {
            // Metrics are diagnostic only: never fail the answer because a registry is broken.
        }
    }

    private void increment(String name) {
        if (registry == null) {
            return;
        }
        try {
            registry.counter(name).increment();
        } catch (RuntimeException ignored) {
            // Fail open; see answerDuration.
        }
    }

    private void increment(String name, String reason) {
        if (registry == null) {
            return;
        }
        try {
            registry.counter(name, "reason", reason).increment();
        } catch (RuntimeException ignored) {
            // Fail open; see answerDuration.
        }
    }
}
