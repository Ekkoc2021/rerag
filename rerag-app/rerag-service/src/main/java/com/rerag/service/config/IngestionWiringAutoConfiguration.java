package com.rerag.service.config;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.InMemoryAnswerCache;
import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.ParserClient;
import com.rerag.service.ingest.ParserClientException;
import com.rerag.service.ingest.ParsedChunk;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.es.ElasticsearchRetrievalConfig;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Wiring shared by every retrieval/persistence combination: the knowledge epoch, the verified
 * answer cache and, once both an index writer and a document version store exist, the ingest
 * service.
 *
 * <p>The epoch and cache are process-local reference implementations; a deployment can replace
 * either port through {@link ConditionalOnMissingBean}. Keeping the epoch unconditional lets the
 * answer API pair the cache with the same instance that ingestion bumps in memory, JDBC and
 * Elasticsearch modes alike.
 *
 * <p>The {@code after} list documents the intended dependency on the retrieval and persistence
 * configurations. In practice those are component-scanned user configurations, which Spring Boot
 * always processes before deferred auto-configurations, so {@link ConditionalOnBean} sees their
 * port beans when deciding whether to register {@link IngestService}. Without a
 * {@link DocumentVersionStore} (for example Elasticsearch retrieval without JDBC persistence) no
 * ingest service is created and the application still starts; the document API then fails closed.
 * Custom auto-configurations that supply a {@link ChunkIndexWriter} or {@link DocumentVersionStore}
 * must run before this class for {@link IngestService} to see them.
 */
@AutoConfiguration(after = {LocalReasoningConfig.class, JdbcPersistenceConfig.class,
        ElasticsearchRetrievalConfig.class})
public class IngestionWiringAutoConfiguration {

    private static final int ANSWER_CACHE_MAX_ENTRIES = 1_000;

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
    @ConditionalOnMissingBean(IngestService.class)
    @ConditionalOnBean({ChunkIndexWriter.class, DocumentVersionStore.class})
    public IngestService ingestService(ObjectProvider<ParserClient> parserClient,
                                       ChunkIndexWriter indexWriter,
                                       DocumentVersionStore versionStore,
                                       KnowledgeEpoch knowledgeEpoch,
                                       ObjectProvider<KnowledgeSpaceSchemaRegistry> schemaRegistry) {
        // The parser is optional so the application can start without ingestion configured; using
        // ingest then fails closed instead of silently dropping a document.
        return new IngestService(
                parserClient.getIfAvailable(IngestionWiringAutoConfiguration::unconfiguredParser),
                indexWriter, versionStore, knowledgeEpoch,
                schemaRegistry.getIfAvailable(KnowledgeSpaceSchemaRegistry::legacyDefault));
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
}
