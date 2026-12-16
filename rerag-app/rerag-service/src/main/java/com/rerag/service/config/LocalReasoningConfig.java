package com.rerag.service.config;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.InMemoryAnswerCache;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.InMemoryDocumentCatalog;
import com.rerag.service.ingest.InMemoryDocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.ParserClient;
import com.rerag.service.ingest.ParserClientException;
import com.rerag.service.ingest.ParsedChunk;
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
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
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
 * <p>The same mode also wires the process-local verified-answer cache and its knowledge epoch,
 * plus the bounded trace store. They are development-only, die with the process, and are
 * intentionally not durable stores. A production deployment replaces {@link TraceStore} with a
 * PostgreSQL-backed adapter through the same port.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "rerag.retrieval", name = "mode", havingValue = "memory")
public class LocalReasoningConfig {

    private static final int ANSWER_CACHE_MAX_ENTRIES = 1_000;
    private static final int TRACE_STORE_MAX_ENTRIES = 10_000;

    /** One process-local index shared by the ingest writer and the online retriever. */
    private final InMemoryEvidenceIndex evidenceIndex = new InMemoryEvidenceIndex();

    @Bean
    @ConditionalOnMissingBean
    public KnowledgeEpoch knowledgeEpoch() {
        return new InMemoryKnowledgeEpoch();
    }

    @Bean
    @ConditionalOnMissingBean
    public AnswerCache answerCache(KnowledgeEpoch knowledgeEpoch,
                                   ObjectProvider<Clock> clock) {
        return new InMemoryAnswerCache(ANSWER_CACHE_MAX_ENTRIES, knowledgeEpoch,
                clock.getIfAvailable(Clock::systemUTC));
    }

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

    @Bean
    @ConditionalOnMissingBean(IngestService.class)
    public IngestService ingestService(ObjectProvider<ParserClient> parserClient,
                                       ChunkIndexWriter indexWriter,
                                       DocumentVersionStore versionStore,
                                       KnowledgeEpoch knowledgeEpoch) {
        // The parser is optional so the application can start without ingestion configured; using
        // ingest then fails closed instead of silently dropping a document.
        return new IngestService(parserClient.getIfAvailable(LocalReasoningConfig::unconfiguredParser),
                indexWriter, versionStore, knowledgeEpoch);
    }

    private static ParserClient unconfiguredParser() {
        return new ParserClient() {
            @Override
            public List<ParsedChunk> parse(String documentId, String filename, String content) {
                throw notConfigured();
            }

            @Override
            public List<ParsedChunk> parsePdf(String documentId, String filename,
                                              byte[] pdfContent) {
                throw notConfigured();
            }
        };
    }

    private static ParserClientException notConfigured() {
        return new ParserClientException(ParserClientException.ERROR_CODE_UNAVAILABLE,
                "Parser service is not configured");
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
