package com.rerag.service.config;

import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.InMemoryDocumentCatalog;
import com.rerag.service.ingest.InMemoryDocumentVersionStore;
import com.rerag.service.observ.InMemoryTraceStore;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import com.rerag.service.retrieval.RetrievalSourceAware;
import com.rerag.service.retrieval.UpsertOutcome;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

/**
 * Process-local retrieval adapters for development and tests. They are non-durable reference
 * implementations, not suitable for a production deployment, and are only registered when
 * {@code rerag.retrieval.mode=memory}. Production supplies its own {@link ChunkIndexWriter},
 * {@link EvidenceRetriever}, {@link DocumentVersionStore} and {@link DocumentCatalog} through the
 * same ports.
 *
 * <p>Both adapters share one {@link InMemoryEvidenceIndex} and expose it through
 * {@link RetrievalSourceAware}; the startup consistency check rejects a configuration that
 * replaces only one of them.
 *
 * <p>The same mode also wires the bounded trace store. It is development-only, dies with the
 * process, and is intentionally not durable. A production deployment replaces
 * {@link TraceStore} with a PostgreSQL-backed adapter through the same port. Shared ingestion
 * wiring (knowledge epoch, answer cache and ingest service) lives in
 * {@link IngestionWiringAutoConfiguration} so it is available in every retrieval mode.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "rerag.retrieval", name = "mode", havingValue = "memory")
public class LocalReasoningConfig {

    private static final int TRACE_STORE_MAX_ENTRIES = 10_000;

    /** One process-local index shared by the ingest writer and the online retriever. */
    private final InMemoryEvidenceIndex evidenceIndex = new InMemoryEvidenceIndex();

    @Bean
    @ConditionalOnMissingBean
    @Conditional(NotJdbcPersistenceCondition.class)
    public TraceStore traceStore() {
        return new InMemoryTraceStore(TRACE_STORE_MAX_ENTRIES);
    }

    @Bean
    @ConditionalOnMissingBean(ChunkIndexWriter.class)
    public ChunkIndexWriter chunkIndexWriter() {
        return new InMemoryChunkIndexWriter(evidenceIndex);
    }

    @Bean
    @ConditionalOnMissingBean(EvidenceRetriever.class)
    public EvidenceRetriever evidenceRetriever() {
        return new InMemoryEvidenceRetriever(evidenceIndex);
    }

    @Bean
    @ConditionalOnMissingBean(DocumentVersionStore.class)
    @Conditional(NotJdbcPersistenceCondition.class)
    public DocumentVersionStore documentVersionStore() {
        return new InMemoryDocumentVersionStore();
    }

    @Bean
    @ConditionalOnMissingBean(DocumentCatalog.class)
    @Conditional(NotJdbcPersistenceCondition.class)
    public DocumentCatalog documentCatalog() {
        return new InMemoryDocumentCatalog();
    }

    /** Delegates writes to the shared index while exposing only the write port. */
    private static final class InMemoryChunkIndexWriter
            implements ChunkIndexWriter, RetrievalSourceAware {

        private final InMemoryEvidenceIndex delegate;

        private InMemoryChunkIndexWriter(InMemoryEvidenceIndex delegate) {
            this.delegate = delegate;
        }

        @Override
        public UpsertOutcome upsert(IndexedChunk chunk) {
            return delegate.upsert(chunk);
        }

        @Override
        public void publishVersion(List<IndexedChunk> chunks) {
            delegate.publishVersion(chunks);
        }

        @Override
        public void withdraw(String chunkId, long documentVersion) {
            delegate.withdraw(chunkId, documentVersion);
        }

        @Override
        public Object retrievalSource() {
            return delegate;
        }
    }

    /** Delegates reads to the shared index while exposing only the read port. */
    private static final class InMemoryEvidenceRetriever
            implements EvidenceRetriever, RetrievalSourceAware {

        private final InMemoryEvidenceIndex delegate;

        private InMemoryEvidenceRetriever(InMemoryEvidenceIndex delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<EvidenceHit> search(EvidenceQuery query) {
            return delegate.search(query);
        }

        @Override
        public Object retrievalSource() {
            return delegate;
        }
    }
}
