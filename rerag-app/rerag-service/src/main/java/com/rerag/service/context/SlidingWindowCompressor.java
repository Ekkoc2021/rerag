package com.rerag.service.context;

import java.util.Objects;

/**
 * Default deterministic compressor: keeps the newest whole messages within the recent-window
 * budgets and produces no summary. Dropped older messages stay searchable through the retriever.
 */
public final class SlidingWindowCompressor implements ContextCompressor {

    public static final String STRATEGY = "sliding-window-v1";

    private final TokenEstimator estimator;

    public SlidingWindowCompressor(TokenEstimator estimator) {
        this.estimator = Objects.requireNonNull(estimator, "estimator");
    }

    @Override
    public CompressedContext compress(CompressRequest request) {
        Objects.requireNonNull(request, "request");
        CompressionWindows.Split split = CompressionWindows.split(request.messages(), estimator,
                request.recentWindowMessages(), request.recentWindowTokens());
        return new CompressedContext(split.kept(), null, false, null, STRATEGY);
    }
}
