package com.rerag.service.retrieval;

import java.util.List;

/**
 * Optional text embedding port used by hybrid retrieval and vectorized indexing. Implementations
 * may perform remote model calls. Any failure is reported as a {@link RuntimeException}; retrieval
 * degrades to BM25-only, while writes surface the failure to the caller.
 */
public interface EmbeddingProvider {

    /** Embeds every text in input order. The returned list has the same size as {@code texts}. */
    List<float[]> embedAll(List<String> texts);

    /** Embeds a single query or document text. */
    float[] embed(String text);
}
