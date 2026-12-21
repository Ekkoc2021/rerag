package com.rerag.service.context;

import java.util.List;
import java.util.Objects;

/**
 * Result of {@link ContextProvider#load}: the assembled bundle plus recall facts used by answer
 * metrics. Provider failures are recorded directly through {@link ContextMetrics} at the adapter
 * call site instead of being duplicated on this result.
 */
public record ContextProviderResult(ContextBundle bundle, boolean recallAttempted,
                                    boolean recallFailed, int recalledCount) {

    public ContextProviderResult {
        Objects.requireNonNull(bundle, "bundle");
        if (recalledCount < 0) {
            throw new IllegalArgumentException("recalledCount must not be negative");
        }
    }

    public ContextProviderResult(ContextBundle bundle) {
        this(bundle, false, false, 0);
    }
}
