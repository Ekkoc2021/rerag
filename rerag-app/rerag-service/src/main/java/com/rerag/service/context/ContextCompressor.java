package com.rerag.service.context;

/**
 * Compresses conversation history into a bounded recent window and/or an incremental summary.
 * Implementations must be safe to call only when the caller decided compaction is triggered.
 */
public interface ContextCompressor {

    CompressedContext compress(CompressRequest request);
}
