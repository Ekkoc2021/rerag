package com.rerag.service.context;

/**
 * Screen for context-provider failure counters ({@code rerag.context.provider.failures} tagged by
 * {@code provider}). Implementations must be fail-open: metrics are diagnostic only and must never
 * change an answer outcome. A no-op implementation is used when no registry is wired.
 */
@FunctionalInterface
public interface ContextMetrics {

    void providerFailure(String provider);

    static ContextMetrics noop() {
        return provider -> {
        };
    }
}
