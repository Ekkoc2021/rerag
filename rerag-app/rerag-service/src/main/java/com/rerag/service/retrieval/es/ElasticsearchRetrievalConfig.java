package com.rerag.service.retrieval.es;

import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EmbeddingProvider;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.HttpReranker;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.RerankProperties;
import com.rerag.service.retrieval.Reranker;
import com.rerag.service.retrieval.RetrievalSourceAware;
import com.rerag.service.retrieval.UpsertOutcome;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the Elasticsearch evidence adapter when {@code rerag.retrieval.mode=elasticsearch}. Both
 * ports share one {@link ElasticsearchClient} and report it as their retrieval source so the
 * startup consistency validator accepts the pair. Existing beans of either port type win.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "rerag.retrieval", name = "mode", havingValue = "elasticsearch")
@EnableConfigurationProperties(ElasticsearchProperties.class)
public class ElasticsearchRetrievalConfig {

    @Bean
    @ConditionalOnMissingBean(ElasticsearchClient.class)
    public ElasticsearchClient elasticsearchClient(ElasticsearchProperties properties) {
        return new ElasticsearchClient(properties);
    }

    @Bean
    @ConditionalOnMissingBean(EvidenceRetriever.class)
    public EvidenceRetriever elasticsearchEvidenceRetriever(
            ElasticsearchClient client, ObjectProvider<EmbeddingProvider> embeddingProvider,
            ObjectProvider<Reranker> reranker) {
        return new ElasticsearchEvidenceRetriever(new ElasticsearchEvidenceIndex(client,
                embeddingProvider.getIfAvailable(), reranker.getIfAvailable()));
    }

    @Bean
    @ConditionalOnMissingBean(ChunkIndexWriter.class)
    public ChunkIndexWriter elasticsearchChunkIndexWriter(
            ElasticsearchClient client, ObjectProvider<EmbeddingProvider> embeddingProvider,
            ObjectProvider<Reranker> reranker) {
        return new ElasticsearchChunkIndexWriter(new ElasticsearchEvidenceIndex(client,
                embeddingProvider.getIfAvailable(), reranker.getIfAvailable()));
    }

    /** Registers the HTTP reranker only when a rerank URL is configured and hybrid mode is on. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "rerag.rerank", name = "url")
    @EnableConfigurationProperties(RerankProperties.class)
    static class RerankConfig {

        @Bean
        @ConditionalOnMissingBean(Reranker.class)
        @ConditionalOnProperty(prefix = "rerag.elasticsearch", name = "hybrid-enabled",
                havingValue = "true")
        public Reranker httpReranker(RerankProperties properties) {
            return new HttpReranker(properties);
        }
    }

    private static final class ElasticsearchEvidenceRetriever
            implements EvidenceRetriever, RetrievalSourceAware {

        private final ElasticsearchEvidenceIndex delegate;

        private ElasticsearchEvidenceRetriever(ElasticsearchEvidenceIndex delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<EvidenceHit> search(EvidenceQuery query) {
            return delegate.search(query);
        }

        @Override
        public Object retrievalSource() {
            return delegate.retrievalSource();
        }
    }

    private static final class ElasticsearchChunkIndexWriter
            implements ChunkIndexWriter, RetrievalSourceAware {

        private final ElasticsearchEvidenceIndex delegate;

        private ElasticsearchChunkIndexWriter(ElasticsearchEvidenceIndex delegate) {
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
        public boolean refreshSearch() {
            return delegate.refreshSearch();
        }

        @Override
        public void withdraw(String chunkId, long documentVersion) {
            delegate.withdraw(chunkId, documentVersion);
        }

        @Override
        public Object retrievalSource() {
            return delegate.retrievalSource();
        }
    }
}
