package com.rerag.service.context;

import java.util.Objects;

/** Test/no-op compressor that keeps every message and never produces a summary. */
public final class NoopContextCompressor implements ContextCompressor {

    @Override
    public CompressedContext compress(CompressRequest request) {
        Objects.requireNonNull(request, "request");
        return new CompressedContext(request.messages(), null, false, null, "noop");
    }
}
