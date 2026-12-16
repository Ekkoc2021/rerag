package com.rerag.service.retrieval.es;

import static org.assertj.core.api.Assertions.assertThat;

import com.rerag.service.config.LocalReasoningConfig;
import com.rerag.service.config.RetrievalConsistencyConfig;
import com.rerag.service.retrieval.ChunkIndexWriter;
import com.rerag.service.retrieval.EvidenceRetriever;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.RetrievalSourceAware;
import com.rerag.service.retrieval.UpsertOutcome;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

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
