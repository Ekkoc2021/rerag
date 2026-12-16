package com.rerag.service.retrieval;

/**
 * Marks a read or write adapter that is backed by a specific retrieval source (an index instance,
 * a remote cluster, or another shared store). Startup checks that the configured
 * {@link ChunkIndexWriter} and {@link EvidenceRetriever} report the same source, so replacing only
 * one port cannot silently split ingest from retrieval.
 */
public interface RetrievalSourceAware {

    /** The shared backend this adapter reads from or writes to. Must be non-null. */
    Object retrievalSource();
}
