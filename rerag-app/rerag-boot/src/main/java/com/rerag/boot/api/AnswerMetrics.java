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
 *
 * <p>Context metrics: {@code rerag.context.load.duration}, {@code rerag.context.tokens{source=...}},
 * {@code rerag.context.summary.runs}, {@code rerag.context.summary.failures},
 * {@code rerag.context.recall.hits}, {@code rerag.context.provider.failures{provider=...}} and
 * {@code rerag.context.rewrite.failures}.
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
    static final String CONTEXT_LOAD_DURATION = "rerag.context.load.duration";
    static final String CONTEXT_TOKENS = "rerag.context.tokens";
    static final String CONTEXT_SUMMARY_RUNS = "rerag.context.summary.runs";
    static final String CONTEXT_SUMMARY_FAILURES = "rerag.context.summary.failures";
    static final String CONTEXT_RECALL_HITS = "rerag.context.recall.hits";
    static final String CONTEXT_PROVIDER_FAILURES = "rerag.context.provider.failures";
    static final String CONTEXT_REWRITE_FAILURES = "rerag.context.rewrite.failures";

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
        recordTimer(ANSWERS_DURATION, duration);
    }

    void contextLoadDuration(Duration duration) {
        recordTimer(CONTEXT_LOAD_DURATION, duration);
    }

    void contextTokens(String source, int tokens) {
        if (tokens <= 0) {
            return;
        }
        addCounter(CONTEXT_TOKENS, tokens, "source", source);
    }

    void contextSummaryRun() {
        increment(CONTEXT_SUMMARY_RUNS);
    }

    void contextSummaryFailure() {
        increment(CONTEXT_SUMMARY_FAILURES);
    }

    void contextRecallHits(int hits) {
        if (hits > 0) {
            addCounter(CONTEXT_RECALL_HITS, hits, null, null);
        }
    }

    void contextProviderFailure(String provider) {
        addCounter(CONTEXT_PROVIDER_FAILURES, 1, "provider", provider);
    }

    void contextRewriteFailure() {
        increment(CONTEXT_REWRITE_FAILURES);
    }

    private void recordTimer(String name, Duration duration) {
        if (registry == null) {
            return;
        }
        try {
            registry.timer(name).record(duration);
        } catch (RuntimeException ignored) {
            // Metrics are diagnostic only: never fail the answer because a registry is broken.
        }
    }

    private void increment(String name) {
        addCounter(name, 1, null, null);
    }

    private void increment(String name, String reason) {
        addCounter(name, 1, "reason", reason);
    }

    private void addCounter(String name, double amount, String tagKey, String tagValue) {
        if (registry == null) {
            return;
        }
        try {
            if (tagKey == null) {
                registry.counter(name).increment(amount);
            } else {
                registry.counter(name, tagKey, tagValue).increment(amount);
            }
        } catch (RuntimeException ignored) {
            // Fail open; see recordTimer.
        }
    }
}
