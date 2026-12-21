package com.rerag.service.context;

import java.util.List;
import java.util.Objects;

/**
 * Assembled, bounded context for one turn. {@code contextFingerprint} is a deterministic hash of
 * the selected items, summary version and providers; it is part of the multi-turn cache key.
 * {@code strategy} records which sources contributed to the bundle.
 */
public record ContextBundle(
        List<ContextItem> items,
        boolean degraded,
        String degradedReason,
        String summaryVersion,
        String contextFingerprint,
        int totalTokens,
        String strategy) {

    public ContextBundle {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        for (ContextItem item : items) {
            Objects.requireNonNull(item, "items must not contain null");
        }
        if (degraded) {
            if (degradedReason == null || degradedReason.isBlank()) {
                throw new IllegalArgumentException(
                        "a degraded context bundle requires a degradation reason");
            }
        } else if (degradedReason != null) {
            throw new IllegalArgumentException(
                    "a non-degraded context bundle must not carry a degradation reason");
        }
        if (contextFingerprint == null || contextFingerprint.isBlank()) {
            throw new IllegalArgumentException("contextFingerprint must not be blank");
        }
        if (totalTokens < 0) {
            throw new IllegalArgumentException("totalTokens must not be negative");
        }
        strategy = Objects.requireNonNull(strategy, "strategy");
        if (strategy.isBlank()) {
            throw new IllegalArgumentException("strategy must not be blank");
        }
    }

    public static ContextBundle empty(String fingerprint) {
        return new ContextBundle(List.of(), false, null, null, fingerprint, 0, "empty");
    }
}
