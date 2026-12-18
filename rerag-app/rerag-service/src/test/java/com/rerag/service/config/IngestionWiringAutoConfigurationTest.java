package com.rerag.service.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.cache.AnswerCache;
import com.rerag.service.cache.CachedAnswer;
import com.rerag.service.cache.CacheKey;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.ParserClient;
import com.rerag.service.ingest.ParsedChunk;
import com.rerag.service.ingest.PublishResult;
import com.rerag.service.persistence.JdbcDocumentCatalog;
import com.rerag.service.persistence.JdbcDocumentVersionStore;
import com.rerag.service.persistence.JdbcPersistenceTestConfig;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import com.rerag.service.retrieval.RetrievalSourceAware;
import com.rerag.service.retrieval.TrustLevel;
import com.rerag.service.retrieval.UpsertOutcome;
import com.rerag.service.retrieval.es.ElasticsearchRetrievalConfig;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class IngestionWiringAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    IngestionWiringAutoConfiguration.class));

    @Test
    void memoryRetrievalWithMemoryPersistenceHasExactlyOneSharedWiringBean() {
        runner.withUserConfiguration(LocalReasoningConfig.class,
                        RetrievalConsistencyConfig.class)
                .withPropertyValues("rerag.retrieval.mode=memory")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertExactlyOneSharedBeans(context);
                    assertThat(context).hasSingleBean(ChunkIndexWriter.class);
                    assertThat(context).hasSingleBean(EvidenceRetriever.class);
                    assertThat(context).hasSingleBean(DocumentVersionStore.class);
                    assertThat(context).hasSingleBean(DocumentCatalog.class);
                });
    }

    @Test
    void memoryRetrievalWithJdbcPersistenceUsesJdbcStoresAndSharedWiring() {
        runner.withUserConfiguration(LocalReasoningConfig.class,
                        RetrievalConsistencyConfig.class, JdbcPersistenceTestConfig.class)
                .withPropertyValues("rerag.retrieval.mode=memory",
                        "rerag.persistence.mode=jdbc")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertExactlyOneSharedBeans(context);
                    assertJdbcStore(context, DocumentVersionStore.class,
                            JdbcDocumentVersionStore.class);
                    assertJdbcStore(context, DocumentCatalog.class, JdbcDocumentCatalog.class);
                });
    }

    @Test
    void elasticsearchRetrievalWithJdbcPersistenceWiresAdaptersStoresAndSharedBeans() {
        runner.withUserConfiguration(LocalReasoningConfig.class,
                        ElasticsearchRetrievalConfig.class,
                        RetrievalConsistencyConfig.class, JdbcPersistenceTestConfig.class)
                .withPropertyValues("rerag.retrieval.mode=elasticsearch",
                        "rerag.persistence.mode=jdbc",
                        "rerag.elasticsearch.url=http://127.0.0.1:9")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertExactlyOneSharedBeans(context);
                    assertThat(context).hasSingleBean(ChunkIndexWriter.class);
                    assertThat(context).hasSingleBean(EvidenceRetriever.class);
                    assertJdbcStore(context, DocumentVersionStore.class,
                            JdbcDocumentVersionStore.class);
                    assertJdbcStore(context, DocumentCatalog.class, JdbcDocumentCatalog.class);
                    Object writerSource = ((RetrievalSourceAware)
                            context.getBean(ChunkIndexWriter.class)).retrievalSource();
                    Object retrieverSource = ((RetrievalSourceAware)
                            context.getBean(EvidenceRetriever.class)).retrievalSource();
                    assertThat(writerSource).isNotNull().isSameAs(retrieverSource);
                });
    }

    @Test
    void elasticsearchRetrievalWithoutJdbcPersistenceHasNoIngestServiceButStillStarts() {
        runner.withUserConfiguration(LocalReasoningConfig.class,
                        ElasticsearchRetrievalConfig.class, RetrievalConsistencyConfig.class)
                .withPropertyValues("rerag.retrieval.mode=elasticsearch",
                        "rerag.elasticsearch.url=http://127.0.0.1:9")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(KnowledgeEpoch.class);
                    assertThat(context).hasSingleBean(AnswerCache.class);
                    assertThat(context).doesNotHaveBean(DocumentVersionStore.class);
                    assertThat(context).doesNotHaveBean(DocumentCatalog.class);
                    assertThat(context).doesNotHaveBean(IngestService.class);
                    assertThat(context).hasSingleBean(ChunkIndexWriter.class);
                    assertThat(context).hasSingleBean(EvidenceRetriever.class);
                });
    }

    @Test
    void elasticsearchRetrievalWithJdbcPersistenceIngestsThroughSharedEpochAndJdbcStore() {
        runner.withUserConfiguration(IngestionWiringTestConfig.class,
                        RetrievalConsistencyConfig.class, JdbcPersistenceTestConfig.class)
                .withPropertyValues("rerag.retrieval.mode=elasticsearch",
                        "rerag.persistence.mode=jdbc")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertExactlyOneSharedBeans(context);

                    AnswerCache cache = context.getBean(AnswerCache.class);
                    KnowledgeEpoch epoch = context.getBean(KnowledgeEpoch.class);
                    long epochBefore = epoch.current();
                    CacheKey key = new CacheKey("A 套餐多少钱？", List.of("retail"),
                            Map.of("product", "A", "region", "GE", "channel", "shop"),
                            Instant.parse("2026-06-01T00:00:00Z"), epochBefore,
                            AnswerCacheProperties.DEFAULT_PIPELINE_VERSION);
                    cache.put(key, new CachedAnswer("30 GEL [1]。",
                            List.of(new CachedAnswer.Citation("c1", 1, "L1", "30 GEL")),
                            Instant.parse("2026-06-01T00:00:00Z")), Duration.ofHours(1));
                    assertThat(cache.get(key)).isPresent();

                    IngestService ingestService = context.getBean(IngestService.class);
                    DocumentMetadata metadata = new DocumentMetadata("doc-es-jdbc", 1,
                            "retail", TrustLevel.OFFICIAL,
                            Map.of("product", "A", "region", "GE", "channel", "shop"),
                            null, null);
                    PublishResult result = ingestService.ingest(metadata, "tariff.md",
                            "30 GEL");

                    assertThat(result.changed()).isTrue();
                    assertThat(result.chunkIds()).containsExactly("doc-es-jdbc:c1");
                    assertThat(epoch.current()).isGreaterThan(epochBefore);
                    assertThat(cache.get(key)).isEmpty();
                    DocumentVersionStore versionStore =
                            context.getBean(DocumentVersionStore.class);
                    assertThat(versionStore.chunkIds("doc-es-jdbc", 1))
                            .contains(java.util.Set.of("doc-es-jdbc:c1"));
                });
    }

    private static void assertExactlyOneSharedBeans(
            org.springframework.boot.test.context.assertj.AssertableApplicationContext context) {
        assertThat(context).hasSingleBean(KnowledgeEpoch.class);
        assertThat(context).hasSingleBean(AnswerCache.class);
        assertThat(context).hasSingleBean(IngestService.class);
        assertThat(context.getBeansOfType(KnowledgeEpoch.class)).hasSize(1);
        assertThat(context.getBeansOfType(AnswerCache.class)).hasSize(1);
        assertThat(context.getBeansOfType(IngestService.class)).hasSize(1);
    }

    private static <T> void assertJdbcStore(
            org.springframework.boot.test.context.assertj.AssertableApplicationContext context,
            Class<T> portType, Class<?> jdbcType) {
        T bean = context.getBean(portType);
        assertThat(AopUtils.isAopProxy(bean)).isTrue();
        assertThat(AopUtils.getTargetClass(bean)).isEqualTo(jdbcType);
    }

    @Configuration(proxyBeanMethods = false)
    static class IngestionWiringTestConfig {

        private final InMemoryEvidenceIndex index = new InMemoryEvidenceIndex();

        @Bean
        ParserClient parserClient() {
            return (documentId, filename, content) ->
                    List.of(new ParsedChunk("c1", "paragraph", List.of(), content, "L1"));
        }

        @Bean
        ChunkIndexWriter chunkIndexWriter() {
            return new SourceAwareWriter(index);
        }

        @Bean
        EvidenceRetriever evidenceRetriever() {
            return new SourceAwareRetriever(index);
        }
    }

    /**
     * Minimal source-aware pair backed by the same in-memory index, standing in for a configured
     * external backend without network access.
     */
    private static final class SourceAwareWriter
            implements ChunkIndexWriter, RetrievalSourceAware {
        private final InMemoryEvidenceIndex delegate;

        private SourceAwareWriter(InMemoryEvidenceIndex delegate) {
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

    private static final class SourceAwareRetriever
            implements EvidenceRetriever, RetrievalSourceAware {
        private final InMemoryEvidenceIndex delegate;

        private SourceAwareRetriever(InMemoryEvidenceIndex delegate) {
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
