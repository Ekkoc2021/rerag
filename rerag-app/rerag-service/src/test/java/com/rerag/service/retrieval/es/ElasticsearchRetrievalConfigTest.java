package com.rerag.service.retrieval.es;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.config.LocalReasoningConfig;
import com.rerag.service.config.RetrievalConsistencyConfig;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.RetrievalSourceAware;
import com.rerag.service.retrieval.EmbeddingProvider;
import com.rerag.service.retrieval.HttpReranker;
import com.rerag.service.retrieval.Reranker;
import com.rerag.service.retrieval.SpringAiEmbeddingProvider;
import com.rerag.service.retrieval.UpsertOutcome;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import rerag.autoconfigure.HybridRetrievalAutoConfiguration;

class ElasticsearchRetrievalConfigTest {

    private final ApplicationContextRunner esRunner = new ApplicationContextRunner()
            .withUserConfiguration(ElasticsearchRetrievalConfig.class,
                    RetrievalConsistencyConfig.class)
            .withPropertyValues("rerag.retrieval.mode=elasticsearch",
                    "rerag.elasticsearch.url=http://127.0.0.1:9");

    @Test
    void elasticsearchModeRegistersBothPortsSharingOneSourceWithoutConnecting() {
        esRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ChunkIndexWriter.class);
            assertThat(context).hasSingleBean(EvidenceRetriever.class);
            Object writerSource = ((RetrievalSourceAware)
                    context.getBean(ChunkIndexWriter.class)).retrievalSource();
            Object retrieverSource = ((RetrievalSourceAware)
                    context.getBean(EvidenceRetriever.class)).retrievalSource();
            assertThat(writerSource).isNotNull().isSameAs(retrieverSource);
        });
    }

    @Test
    void memoryModeDoesNotActivateElasticsearchAdapters() {
        new ApplicationContextRunner()
                .withUserConfiguration(LocalReasoningConfig.class,
                        ElasticsearchRetrievalConfig.class, RetrievalConsistencyConfig.class)
                .withPropertyValues("rerag.retrieval.mode=memory",
                        "rerag.elasticsearch.url=http://127.0.0.1:9")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ChunkIndexWriter.class))
                            .isNotInstanceOf(ElasticsearchEvidenceIndex.class);
                    assertThat(((RetrievalSourceAware)
                            context.getBean(ChunkIndexWriter.class)).retrievalSource())
                            .isSameAs(((RetrievalSourceAware)
                                    context.getBean(EvidenceRetriever.class)).retrievalSource())
                            .isNotInstanceOf(ElasticsearchClient.class);
                });
    }

    @Test
    void missingPortBeansBackOffWhenCallerSuppliesCustomWriter() {
        Object customSource = new Object();
        new ApplicationContextRunner()
                .withUserConfiguration(ElasticsearchRetrievalConfig.class)
                .withPropertyValues("rerag.retrieval.mode=elasticsearch",
                        "rerag.elasticsearch.url=http://127.0.0.1:9")
                .withBean(ChunkIndexWriter.class, () -> new CustomWriter(customSource))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ChunkIndexWriter.class))
                            .isInstanceOf(CustomWriter.class);
                    assertThat(context).hasSingleBean(ChunkIndexWriter.class);
                    assertThat(context).hasSingleBean(EvidenceRetriever.class);
                });
    }

    @Test
    void hybridEnabledRegistersSpringAiEmbeddingProviderWhenEmbeddingModelExists() {
        hybridRunner()
                .withPropertyValues("rerag.elasticsearch.hybrid-enabled=true")
                .withBean(EmbeddingModel.class, () -> Mockito.mock(EmbeddingModel.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(EmbeddingProvider.class);
                    assertThat(context.getBean(EmbeddingProvider.class))
                            .isInstanceOf(SpringAiEmbeddingProvider.class);
                });
    }

    @Test
    void hybridDisabledDoesNotRegisterEmbeddingProviderEvenWhenModelExists() {
        hybridRunner()
                .withPropertyValues("rerag.elasticsearch.hybrid-enabled=false")
                .withBean(EmbeddingModel.class, () -> Mockito.mock(EmbeddingModel.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(EmbeddingProvider.class)).isEmpty();
                });
    }

    @Test
    void hybridEnabledWithoutEmbeddingModelDoesNotRegisterProvider() {
        hybridRunner()
                .withPropertyValues("rerag.elasticsearch.hybrid-enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(EmbeddingProvider.class)).isEmpty();
                });
    }

    @Test
    void configuredRerankUrlRegistersHttpRerankerOnlyWhenHybridEnabled() {
        hybridRunner()
                .withPropertyValues(
                        "rerag.elasticsearch.hybrid-enabled=true",
                        "rerag.rerank.url=http://127.0.0.1:9/rerank",
                        "rerag.rerank.model=rerank-model")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(Reranker.class);
                    assertThat(context.getBean(Reranker.class)).isInstanceOf(HttpReranker.class);
                });

        hybridRunner()
                .withPropertyValues(
                        "rerag.elasticsearch.hybrid-enabled=false",
                        "rerag.rerank.url=http://127.0.0.1:9/rerank",
                        "rerag.rerank.model=rerank-model")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(Reranker.class)).isEmpty();
                });

        hybridRunner()
                .withPropertyValues("rerag.elasticsearch.hybrid-enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(Reranker.class)).isEmpty();
                });
    }

    @Test
    void combinedContextRegistersExactlyOneProviderAndOneReranker() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        FakeOpenAiEmbeddingAutoConfiguration.class,
                        HybridRetrievalAutoConfiguration.class))
                .withUserConfiguration(ElasticsearchRetrievalConfig.class,
                        RetrievalConsistencyConfig.class)
                .withPropertyValues(
                        "spring.ai.openai.api-key=test-key",
                        "rerag.retrieval.mode=elasticsearch",
                        "rerag.elasticsearch.url=http://127.0.0.1:9",
                        "rerag.elasticsearch.hybrid-enabled=true",
                        "rerag.rerank.url=http://127.0.0.1:9/rerank",
                        "rerag.rerank.model=rerank-model")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(EmbeddingProvider.class)).hasSize(1);
                    assertThat(context.getBean(EmbeddingProvider.class))
                            .isInstanceOf(SpringAiEmbeddingProvider.class);
                    assertThat(context.getBeansOfType(Reranker.class)).hasSize(1);
                    assertThat(context.getBean(Reranker.class)).isInstanceOf(HttpReranker.class);
                    assertThat(context).hasSingleBean(ChunkIndexWriter.class);
                    assertThat(context).hasSingleBean(EvidenceRetriever.class);
                });
    }

    @Test
    void memoryModeWithHybridPropertiesRegistersNoProviderOrReranker() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        FakeOpenAiEmbeddingAutoConfiguration.class,
                        HybridRetrievalAutoConfiguration.class))
                .withUserConfiguration(LocalReasoningConfig.class,
                        ElasticsearchRetrievalConfig.class, RetrievalConsistencyConfig.class)
                .withPropertyValues(
                        "spring.ai.openai.api-key=test-key",
                        "rerag.retrieval.mode=memory",
                        "rerag.elasticsearch.url=http://127.0.0.1:9",
                        "rerag.elasticsearch.hybrid-enabled=true",
                        "rerag.rerank.url=http://127.0.0.1:9/rerank",
                        "rerag.rerank.model=rerank-model")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(EmbeddingProvider.class)).isEmpty();
                    assertThat(context.getBeansOfType(Reranker.class)).isEmpty();
                });
    }

    private ApplicationContextRunner hybridRunner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HybridRetrievalAutoConfiguration.class))
                .withUserConfiguration(ElasticsearchRetrievalConfig.class,
                        RetrievalConsistencyConfig.class)
                .withPropertyValues("rerag.retrieval.mode=elasticsearch",
                        "rerag.elasticsearch.url=http://127.0.0.1:9");
    }

    /** Equivalent to Spring AI's OpenAI embedding auto-configuration providing an EmbeddingModel. */
    @AutoConfiguration(before = HybridRetrievalAutoConfiguration.class)
    @ConditionalOnProperty(name = "spring.ai.openai.api-key")
    static class FakeOpenAiEmbeddingAutoConfiguration {

        @Bean
        @ConditionalOnMissingBean(EmbeddingModel.class)
        public EmbeddingModel openAiEmbeddingModel() {
            return Mockito.mock(EmbeddingModel.class);
        }
    }

    private static final class CustomWriter implements ChunkIndexWriter, RetrievalSourceAware {
        private final Object source;

        private CustomWriter(Object source) {
            this.source = source;
        }

        @Override
        public UpsertOutcome upsert(IndexedChunk chunk) {
            throw new UnsupportedOperationException("custom writer");
        }

        @Override
        public void publishVersion(List<IndexedChunk> chunks) {
            throw new UnsupportedOperationException("custom writer");
        }

        @Override
        public void withdraw(String chunkId, long documentVersion) {
            throw new UnsupportedOperationException("custom writer");
        }

        @Override
        public Object retrievalSource() {
            return source;
        }
    }
}
