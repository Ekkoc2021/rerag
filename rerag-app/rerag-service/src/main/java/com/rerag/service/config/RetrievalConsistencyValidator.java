package com.rerag.service.config;

import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.RetrievalSourceAware;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * Startup guard against a split retrieval configuration. A writer and a retriever must either both
 * be absent (a custom graph handles retrieval elsewhere) or both be present, source-aware, and
 * report the same backend. Replacing only one port would otherwise make ingest and online
 * retrieval disagree about the current index.
 */
final class RetrievalConsistencyValidator implements SmartInitializingSingleton {

    private final ObjectProvider<ChunkIndexWriter> writers;
    private final ObjectProvider<EvidenceRetriever> retrievers;

    RetrievalConsistencyValidator(ObjectProvider<ChunkIndexWriter> writers,
                                  ObjectProvider<EvidenceRetriever> retrievers) {
        this.writers = writers;
        this.retrievers = retrievers;
    }

    @Override
    public void afterSingletonsInstantiated() {
        ChunkIndexWriter writer = unique(writers, ChunkIndexWriter.class);
        EvidenceRetriever retriever = unique(retrievers, EvidenceRetriever.class);
        if (writer == null && retriever == null) {
            return;
        }
        if (writer == null || retriever == null) {
            throw new IllegalStateException("ChunkIndexWriter and EvidenceRetriever must be provided"
                    + " together; otherwise ingest and retrieval can diverge");
        }
        Object writerSource = source(writer, "ChunkIndexWriter");
        Object retrieverSource = source(retriever, "EvidenceRetriever");
        if (writerSource != retrieverSource) {
            throw new IllegalStateException("ChunkIndexWriter and EvidenceRetriever must share the"
                    + " same retrieval source; replacing only one port would split writes and reads");
        }
    }

    private static <T> T unique(ObjectProvider<T> provider, Class<T> type) {
        try {
            return provider.getIfUnique();
        } catch (NoUniqueBeanDefinitionException failure) {
            throw new IllegalStateException("Multiple " + type.getSimpleName()
                    + " beans are not supported; provide exactly one", failure);
        }
    }

    private static Object source(Object port, String name) {
        if (!(port instanceof RetrievalSourceAware aware)) {
            throw new IllegalStateException(name + " must implement RetrievalSourceAware so the"
                    + " application can verify it shares a source with the other retrieval port");
        }
        Object source = aware.retrievalSource();
        if (source == null) {
            throw new IllegalStateException(name + " must report a non-null retrieval source");
        }
        return source;
    }
}
